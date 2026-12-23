"""Owned musical construction from attributed Artist native factors.

These compilers emit the musical decisions themselves into the independent
file. The receiver supplies generic arithmetic, exact assignment and bounded
term evaluation. No repertoire lookup, receiver training or descriptive prompt
stands in for phrase, harmonic, motivic or polyphonic construction.
"""
from __future__ import annotations

from copy import deepcopy
from collections import Counter, defaultdict
from fractions import Fraction
from hashlib import sha256
import json
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, keyed, random_functions,
    owned_profile_domain,
)


def _positive_integer(value, label):
    if type(value) is not int or value <= 0:
        fail("invalid_musical_domain", "Native musical count or tick extent must be a positive integer", field=label)
    return value


def _distribution(rows, label, *, integers=False, positive=False, allow_empty=False):
    if not isinstance(rows, list) or (not rows and not allow_empty):
        fail("unacquired_music_distribution", "An actual acquired musical distribution is required", field=label)
    for row in rows:
        _positive_integer(row.get("weight"), label + ".weight")
        if integers and type(row.get("value")) is not int:
            fail("invalid_music_distribution", "Native musical values must use their exact integer unit", field=label)
        if positive and row["value"] <= 0:
            fail("invalid_music_distribution", "Native event duration must be positive", field=label)
    return deepcopy(rows)


def musical_math(prefix="music"):
    """Stable exact-factor ranking and native musical clock operations."""
    functions = random_functions()
    define = lambda name, parameters, body: functions.update({prefix + "." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call(prefix + "." + name, *args)
    earlier = Q("lt", {"op": "numeric.compare-sums", "left": G(V("candidate"), "/factors"), "right": G(V("row"), "/factors")}, C(0))
    insert = L([("index", Fold(Range(C(0), Len(V("ordered"))), Len(V("ordered")),
        T(Both(Q("eq", V("acc"), Len(V("ordered"))), L([("row", At(V("ordered"), V("item")))], earlier)), V("item"), V("acc"))))],
        Concat(Map(Range(C(0), V("index")), At(V("ordered"), V("item"))), List(V("candidate")),
            Map(Range(V("index"), Len(V("ordered"))), At(V("ordered"), V("item")))))
    define("rank", ["rows", "capacity"], Require(Q("gt", V("capacity"), C(0)), Fold(V("rows"), C([]),
        L([("inserted", insert)], Map(Range(C(0), T(Q("lt", Len(V("inserted")), V("capacity")), Len(V("inserted")), V("capacity"))),
            At(V("inserted"), V("item")))), "candidate", "ordered"), "positive-owned-musical-beam"))
    define("probability-cost", ["weight", "total"], Require(Both(Q("gt", V("weight"), C(0)), Q("ge", V("total"), V("weight"))),
        A("neg", A("log", A("div", V("weight"), V("total")))), "positive-acquired-musical-probability"))
    define("variation-cost", ["seed", "temperature"], Require(Q("ge", V("temperature"), C(0.0)),
        A("mul", V("temperature"), A("log", A("neg", A("log", A("div",
            Z("add", Call("drawIndex", C(2**32 - 1), V("seed"), C(0)), C(1)), C(float(2**32))))))),
        "actual-owned-musical-exploration-scale"))
    define("convert-ticks", ["ticks", "sourceResolution", "targetResolution"], L([("numerator", Z("mul", V("ticks"), V("targetResolution")))],
        Require(Both(Q("gt", V("sourceResolution"), C(0)), Q("gt", V("targetResolution"), C(0)),
            Q("eq", Z("rem", V("numerator"), V("sourceResolution")), C(0))), Z("div", V("numerator"), V("sourceResolution")),
            "lossless-owned-musical-clock-conversion")))
    define("pitch", ["degree", "tonic", "scale", "period"], Z("add", V("tonic"), Z("add",
        Z("mul", V("period"), Z("div", Z("sub", V("degree"), Z("rem", V("degree"), Len(V("scale")))), Len(V("scale")))),
        At(V("scale"), Z("rem", V("degree"), Len(V("scale")))))))
    define("class", ["pitch", "tonic", "period"], Z("rem", Z("sub", V("pitch"), V("tonic")), V("period")))
    define("log-add", ["a", "b"], L([("maximum", A("max", V("a"), V("b")))],
        A("add", V("maximum"), A("log", A("add", A("exp", A("sub", V("a"), V("maximum"))), A("exp", A("sub", V("b"), V("maximum"))))))))
    log_draw = Fold(V("choices"), R(found=C(False), value=C(None), score=C(0.0)), L([
        ("uniform", A("div", Z("add", Call("drawIndex", C(2**53 - 1), R(seed=V("seed"), choice=V("choice")), C(0)), C(1)), C(float(2**53)))),
        ("score", A("sub", G(V("choice"), "/logMass"), A("log", A("neg", A("log", V("uniform"))))))],
        T(Either({"op": "not", "value": G(V("acc"), "/found")}, Q("gt", V("score"), G(V("acc"), "/score"))),
            R(found=C(True), value=G(V("choice"), "/value"), score=V("score")), V("acc"))), "choice")
    define("log-draw", ["choices", "seed"], L([("selection", log_draw)], Require(G(V("selection"), "/found"), G(V("selection"), "/value"), "nonempty-owned-log-mass-choice")))
    return functions


def compile_form(era_id, form, functions, *, retain_graph=False):
    """Sparse obligation dynamic program with conditional weighted sampling.

    Reachable states retain their exact obligation sets and predecessor edges.
    This avoids an arbitrary fixed bitmask/obligation cap and does not enumerate
    all completed songs. Probability masses use the file's declared strict
    numeric policy in log space; no probability is replaced by a forced form.
    """
    functions.update(musical_math())
    states = keyed(form["states"])
    names = sorted(states)
    indices = {name: index for index, name in enumerate(names)}
    required = sorted(set(form["requiredFunctions"]))
    if not names or not form["startStates"] or not form["endStates"]:
        fail("unacquired_musical_form", "Artist form needs actual entry and terminal states")
    if any(name not in states for name in [*form["startStates"], *form["endStates"]]):
        fail("invalid_musical_form", "Form boundary references an absent actual state")
    choices = []
    for previous in [*names, None]:
        row = []
        next_names = form["startStates"] if previous is None else states[previous]["next"]
        if len(set(next_names)) != len(next_names):
            fail("invalid_musical_form", "A transition must aggregate its native evidence rather than duplicate identity")
        transition_weights = form.get("startWeights", {}) if previous is None else states[previous].get("nextWeights", {})
        for name in next_names:
            if name not in states:
                fail("invalid_musical_form", "Form transition references an absent actual state", state=name)
            durations = states[name]["durations"]
            if len(set(durations)) != len(durations):
                fail("invalid_musical_form", "Section duration distribution repeats an unaggregated native value")
            for duration in durations:
                _positive_integer(duration, "form.duration")
                uniform = form.get("sampling") == "uniform-feasible"
                transition = transition_weights.get(name, 1 if uniform else None)
                duration_weight = states[name].get("durationWeights", {}).get(str(duration),
                    states[name].get("durationWeights", {}).get(duration, 1 if uniform else None))
                _positive_integer(transition, "form.transitionWeight")
                _positive_integer(duration_weight, "form.durationWeight")
                row.append({"index": indices[name], "state": name, "bars": duration,
                    "fulfills": sorted(set(states[name]["functions"]) & set(required)),
                    "logWeight": math.log(transition) + math.log(duration_weight)})
        choices.append(row)
    from .knowledge_music_form import context_transitions
    learned = context_transitions(form, choices)
    if learned:
        initial_choices = At(C(learned["withoutContext"]), G(V("source"), "/previous"))
        with_history = At(C(learned["withContext"]), Z("sub", G(V("source"), "/context"), C(1)))
        available_choices = T(Q("eq", G(V("source"), "/context"), C(0)), initial_choices, with_history)
        next_context = {"context": G(V("choice"), "/nextContext")}
    else:
        available_choices = At(C(choices), G(V("source"), "/previous"))
        next_context = {}
    initial = {"key": "initial", "elapsed": 0, "previous": len(names), "fulfilled": [], "parents": [], "logMass": 0.0,
        **({"context": 0} if learned else {})}
    add_edge = L([("elapsed", Z("add", G(V("source"), "/elapsed"), G(V("choice"), "/bars"))),
        ("fulfilled", {"op": "sort", "value": {"op": "unique", "value": Concat(G(V("source"), "/fulfilled"), G(V("choice"), "/fulfills"))}}),
        ("key", {"op": "digest", "domain": "artist-form-state/v1", "value": R(elapsed=V("elapsed"), previous=G(V("choice"), "/index"),
            fulfilled=V("fulfilled"), **next_context)}),
        ("edgeMass", A("add", G(V("source"), "/logMass"), G(V("choice"), "/logWeight"))),
        ("edge", R(fromKey=G(V("source"), "/key"), choice=V("choice"), logMass=V("edgeMass"))),
        ("existing", Filter(V("nodes"), Q("eq", G(V("item"), "/key"), V("key"))))],
        T(Q("eq", Len(V("existing")), C(0)), Concat(V("nodes"), List(R(key=V("key"), elapsed=V("elapsed"), previous=G(V("choice"), "/index"),
            fulfilled=V("fulfilled"), parents=List(V("edge")), logMass=V("edgeMass"), **next_context))),
            Map(V("nodes"), T(Q("eq", G(V("node"), "/key"), V("key")), Merge(V("node"), R(parents=Concat(G(V("node"), "/parents"), List(V("edge"))),
                logMass=Call("music.log-add", G(V("node"), "/logMass"), V("edgeMass")))), V("node")), "node")))
    graph = Fold(Range(C(0), I("/bars")), List(C(initial)), Fold(Filter(V("graph"), Q("eq", G(V("item"), "/elapsed"), V("bar"))), V("graph"),
        Fold(Filter(available_choices, Q("le", Z("add", G(V("source"), "/elapsed"), G(V("item"), "/bars")), I("/bars"))),
            V("sourceGraph"), add_edge, "choice", "nodes"), "source", "sourceGraph"), "bar", "graph")
    endings = Filter(V("graph"), Both(Q("eq", G(V("node"), "/elapsed"), I("/bars")),
        Q("in", G(V("node"), "/previous"), C([indices[name] for name in form["endStates"]])), Q("eq", Len(G(V("node"), "/fulfilled")), C(len(required)))), "node")
    step = L([("node", G(V("path"), "/node")), ("edge", Call("music.log-draw", Map(G(V("node"), "/parents"),
        R(value=V("item"), logMass=G(V("item"), "/logMass"))), R(seed=I("/seed"), era=C(era_id), node=G(V("node"), "/key")))),
        ("parent", At(Filter(V("graph"), Q("eq", G(V("item"), "/key"), G(V("edge"), "/fromKey"))), C(0)))],
        R(node=V("parent"), sections=Concat(List(Merge(G(V("edge"), "/choice"), R(startBar=G(V("parent"), "/elapsed")))), G(V("path"), "/sections"))))
    sampled = Fold(Range(C(0), I("/bars")), R(node=Call("music.log-draw", Map(endings, R(value=V("item"), logMass=G(V("item"), "/logMass"))),
        R(seed=I("/seed"), era=C(era_id), field=C("terminal"))), sections=C([])),
        T(Q("gt", G(V("path"), "/node/elapsed"), C(0)), step, V("path")), "reverseIndex", "path")
    result = R(sections=Map(G(V("sampled"), "/sections"), Merge(V("item"), R(ordinal=V("index")))),
        requiredFunctions=C(required), sampling=C("history-conditioned-sparse-log-mass" if learned else "sparse-log-mass-conditioned-on-native-obligations"),
        retainedStates=Len(V("graph")))
    if retain_graph:
        result = Merge(result, R(nodes=V("graph"), endings=endings))
    return L([("graph", graph), ("sampled", sampled)], result)


def compile_sequence(prefix, grammar, source_resolution, functions):
    """An exact-time semi-Markov path with acquired transition/duration costs.

    Feasibility is independent of beam ranking. Every retained continuation has
    a legal terminal path; truncating the beam never claims a global optimum.
    """
    states = keyed(grammar["states"])
    names = sorted(states)
    if not names:
        fail("unacquired_music_grammar", "The native musical grammar has no actual states", grammar=prefix)
    indices = {name: index for index, name in enumerate(names)}
    starts = _distribution(grammar["starts"], prefix + ".starts")
    endings = grammar["ends"]
    if not endings or any(name not in states for name in endings):
        fail("invalid_musical_grammar", "Musical terminal states must name actual grammar states", grammar=prefix)
    choices = []
    for previous in [*names, None]:
        transitions = starts if previous is None else _distribution(states[previous]["next"], prefix + ".next", allow_empty=previous in endings)
        total = sum(row["weight"] for row in transitions)
        row = []
        for transition in transitions:
            target = transition["value"]
            if target not in states:
                fail("invalid_musical_grammar", "Musical transition names an absent native state", grammar=prefix, target=target)
            durations = _distribution(states[target]["durations"], prefix + ".durations", integers=True, positive=True)
            duration_total = sum(choice["weight"] for choice in durations)
            for duration in durations:
                row.append({"state": target, "index": indices[target], "sourceTicks": duration["value"],
                    "transitionWeight": transition["weight"], "transitionTotal": total,
                    "durationWeight": duration["weight"], "durationTotal": duration_total,
                    "native": states[target]})
        choices.append(row)
    options = Map(C(choices), Map(V("row"), Merge(V("choice"), R(durationTicks=Call("music.convert-ticks",
        G(V("choice"), "/sourceTicks"), C(source_resolution), V("resolution")))), "choice"), "row")
    feasible = Both(Q("le", G(V("choice"), "/durationTicks"), V("remaining")),
        At(At(V("table"), Z("sub", V("remaining"), G(V("choice"), "/durationTicks"))), G(V("choice"), "/index")))
    cell = T(Q("eq", V("remaining"), C(0)), Q("in", V("previous"), C([indices[name] for name in endings])),
        Q("gt", Len(Filter(At(V("options"), V("previous")), feasible, "choice")), C(0)))
    table = Fold(Range(C(0), Z("add", V("length"), C(1))), C([]),
        Concat(V("table"), List(Map(Range(C(0), C(len(names) + 1)), cell, "previous"))), "remaining", "table")
    expanded = L([("remaining", Z("sub", V("length"), G(V("path"), "/elapsed"))),
        ("choices", Filter(At(V("options"), G(V("path"), "/previous")), feasible, "choice"))],
        Map(V("choices"), R(elapsed=Z("add", G(V("path"), "/elapsed"), G(V("choice"), "/durationTicks")), previous=G(V("choice"), "/index"),
            segments=Concat(G(V("path"), "/segments"), List(Merge(V("choice"), R(startTick=G(V("path"), "/elapsed"))))),
            factors=Concat(G(V("path"), "/factors"), List(Call("music.probability-cost", G(V("choice"), "/transitionWeight"), G(V("choice"), "/transitionTotal")),
                Call("music.probability-cost", G(V("choice"), "/durationWeight"), G(V("choice"), "/durationTotal")),
                Call("music.variation-cost", R(seed=V("seed"), prefix=C(prefix), prior=G(V("path"), "/segments"), choice=V("choice")), V("temperature"))))), "choice"))
    advance = L([("expanded", Fold(V("beam"), C([]), Concat(V("acc"), T(Q("eq", G(V("path"), "/elapsed"), V("length")), List(V("path")), expanded)), "path"))],
        Call("music.rank", V("expanded"), V("capacity")))
    body = L([("options", options), ("table", table)], T(At(At(V("table"), V("length")), C(len(names))),
        Fold(Range(C(0), V("length")), List(R(elapsed=C(0), previous=C(len(names)), segments=C([]), factors=C([]))), advance, "step", "beam"), C([])))
    functions[prefix] = {"parameters": ["length", "resolution", "seed", "capacity", "temperature"], "body": Require(Q("gt", V("length"), C(0)), body, "positive-musical-span")}


def _motif_functions(prefix, family, era, functions):
    """Construct new relative material, with exact rhythm closure and anchors."""
    source_resolution = era["rhythmTicksPerBeat"]
    scale, period = era["pitch"]["scale"], era["pitch"]["tuning"]["semitonesPerOctave"]
    rhythms = _distribution(family["rhythms"], prefix + ".rhythms", integers=True, positive=True)
    intervals = _distribution(family["intervals"], prefix + ".intervals", integers=True)
    initial = _distribution(family["initialDegrees"], prefix + ".initialDegrees", integers=True)
    articulations = _distribution(family["articulations"], prefix + ".articulations")
    velocities = _distribution(family["velocities"], prefix + ".velocities")
    for row in velocities:
        if not 0 <= finite(row["value"]) <= 1:
            fail("invalid_music_dynamics", "Artist velocity exceeds its declared unit interval", family=prefix)
    minimum_events = _positive_integer(family["minimumEvents"], prefix + ".minimumEvents")
    maximum_events = _positive_integer(family["maximumEvents"], prefix + ".maximumEvents")
    if maximum_events < minimum_events:
        fail("invalid_motif_grammar", "Motif event bounds are inverted", family=prefix)
    anchors = deepcopy(family["anchors"])
    weights = family["factors"]
    for field in ("unresolvedAnchor", "movement", "contour", "syncopation"):
        if finite(weights[field]) < 0:
            fail("invalid_music_factor", "Musical constraint costs require their actual nonnegative source weights", field=field)
    for anchor in anchors:
        if anchor["position"] not in ("first", "last", "metric") or anchor["mode"] not in ("hard", "soft"):
            fail("invalid_motif_anchor", "Motif anchors need an actual position and obligation policy")
        if anchor["position"] == "metric":
            _positive_integer(anchor["periodTicks"], "anchor.periodTicks")
            if type(anchor["offsetTicks"]) is not int or not 0 <= anchor["offsetTicks"] < anchor["periodTicks"]:
                fail("invalid_motif_anchor", "Metric anchor residue must lie in its actual native period")
    metric = family["metricAccent"]
    if not metric or any(finite(value) < 0 for value in metric):
        fail("unacquired_music_metric", "Artist syncopation requires an actual nonnegative native metric grid")
    lower, upper = family["tessitura"]
    if type(lower) is not int or type(upper) is not int or lower > upper:
        fail("invalid_music_tessitura", "Motif tessitura must retain its actual pitch unit")
    rhythm_rows = Map(C(rhythms), Merge(V("item"), R(sourceTicks=G(V("item"),"/value"),
        value=Call("music.convert-ticks", G(V("item"), "/value"), C(source_resolution), V("resolution")))))
    from .knowledge_music_rhythm import rhythm_cost
    rhythm_response=rhythm_cost(prefix,family.get("contextualRhythm"),functions)
    baseline_rhythm=Call("music.probability-cost",G(V("rhythm"),"/weight"),C(sum(row["weight"] for row in rhythms)))
    path_events=G(V("path"),"/events")
    rhythmic_cost=(Call(rhythm_response,
        Z("rem",Call("music.convert-ticks",G(V("path"),"/elapsed"),V("resolution"),C(source_resolution)),C(source_resolution)),
        T(Q("eq",Len(path_events),C(0)),C(0),G(At(path_events,Z("sub",Len(path_events),C(1))),"/sourceDurationTicks")),
        G(V("rhythm"),"/sourceTicks"),baseline_rhythm) if rhythm_response else baseline_rhythm)
    reachable = Fold(Range(C(0), Z("add", V("length"), C(1))), C([]), Concat(V("table"), List(T(Q("eq", V("remaining"), C(0)), C(True),
        Q("gt", Len(Filter(V("rhythms"), Both(Q("le", G(V("choice"), "/value"), V("remaining")),
            At(V("table"), Z("sub", V("remaining"), G(V("choice"), "/value")))), "choice")), C(0))))), "remaining", "table")
    anchor_active = Either(Both(Q("eq", G(V("anchor"), "/position"), C("first")), Q("eq", Len(G(V("path"), "/events")), C(0))),
        Both(Q("eq", G(V("anchor"), "/position"), C("last")), Q("eq", V("end"), V("length"))),
        Both(Q("eq", G(V("anchor"), "/position"), C("metric")), Q("eq", Z("rem", G(V("path"), "/elapsed"),
            Call("music.convert-ticks", G(V("anchor"), "/periodTicks"), C(source_resolution), V("resolution"))),
            Call("music.convert-ticks", G(V("anchor"), "/offsetTicks"), C(source_resolution), V("resolution")))))
    chord = At(Filter(V("harmony"), Both(Q("le", G(V("item"), "/startTick"), G(V("path"), "/elapsed")),
        Q("gt", Z("add", G(V("item"), "/startTick"), G(V("item"), "/durationTicks")), G(V("path"), "/elapsed")))), C(0))
    chord_class = Call("music.class", V("pitch"), V("tonic"), C(period))
    candidate = L([("degree", T(Q("eq", Len(G(V("path"), "/events")), C(0)), G(V("step"), "/value"), Z("add", G(V("path"), "/degree"), G(V("step"), "/value")))),
        ("pitch", Call("music.pitch", V("degree"), V("tonic"), C(scale), C(period))),
        ("end", Z("add", G(V("path"), "/elapsed"), G(V("rhythm"), "/value"))),
        ("anchors", Filter(C(anchors), anchor_active, "anchor")), ("chord", chord),
        ("resolved", Q("in", chord_class, G(V("chord"), "/native/pitchClasses"))),
        ("hard", Q("gt", Len(Filter(V("anchors"), Q("eq", G(V("item"), "/mode"), C("hard")))), C(0)))],
        T(Both(Q("ge", V("pitch"), C(lower)), Q("le", V("pitch"), C(upper)), Either({"op": "not", "value": V("hard")}, V("resolved")),
            Either(Q("lt", V("end"), V("length")), Q("ge", Z("add", Len(G(V("path"), "/events")), C(1)), C(minimum_events)))),
            List(R(elapsed=V("end"), degree=V("degree"), events=Concat(G(V("path"), "/events"), List(R(degree=V("degree"), pitch=V("pitch"),
                startTick=G(V("path"), "/elapsed"), durationTicks=G(V("rhythm"), "/value"),
                sourceDurationTicks=G(V("rhythm"),"/sourceTicks"), role=C(family["role"]),
                anchor=Q("gt", Len(V("anchors")), C(0)), harmony=G(V("chord"), "/state"),
                velocity=Call("weighted", C(velocities), R(seed=V("seed"), path=G(V("path"), "/events"), degree=V("degree"), field=C("velocity"))),
                articulation=Call("weighted", C(articulations), R(seed=V("seed"), path=G(V("path"), "/events"), degree=V("degree"), field=C("articulation")))))),
                factors=Concat(G(V("path"), "/factors"), List(
                    Call("music.probability-cost", G(V("step"), "/weight"), T(Q("eq", Len(G(V("path"), "/events")), C(0)), C(sum(row["weight"] for row in initial)), C(sum(row["weight"] for row in intervals)))),
                    rhythmic_cost,
                    T(Both(Q("gt", Len(V("anchors")), C(0)), {"op": "not", "value": V("resolved")}), C(weights["unresolvedAnchor"]), C(0.0)),
                    A("mul", C(weights["movement"]), T(Q("eq", Len(G(V("path"), "/events")), C(0)), C(0.0), A("abs", A("sub", V("degree"), G(V("path"), "/degree"))))),
                    A("mul", C(weights["contour"]), A("pow", A("sub", V("degree"), A("add", C(family["contour"][0]), A("mul",
                        A("sub", C(family["contour"][1]), C(family["contour"][0])), A("div", G(V("path"), "/elapsed"), V("length"))))), C(2.0))),
                    A("mul", C(weights["syncopation"]), At(C(metric), Z("rem", Call("music.convert-ticks", G(V("path"), "/elapsed"), V("resolution"), C(source_resolution)), C(len(metric))))),
                    Call("music.variation-cost", R(seed=V("seed"), path=G(V("path"), "/events"), degree=V("degree"), rhythm=V("rhythm")), V("temperature")))))), C([])))
    expansion = L([("remaining", Z("sub", V("length"), G(V("path"), "/elapsed"))),
        ("rhythmChoices", Filter(V("rhythms"), Both(Q("le", G(V("choice"), "/value"), V("remaining")),
            At(V("reachable"), Z("sub", V("remaining"), G(V("choice"), "/value")))), "choice")),
        ("steps", T(Q("eq", Len(G(V("path"), "/events")), C(0)), C(initial), C(intervals)))],
        Fold(V("rhythmChoices"), C([]), Concat(V("rhythmCandidates"), Fold(V("steps"), C([]), Concat(V("acc"), candidate), "step")), "rhythm", "rhythmCandidates"))
    beam = Fold(Range(C(0), C(maximum_events)), List(R(elapsed=C(0), degree=C(0), events=C([]), factors=C([]))),
        Call("music.rank", Fold(V("beam"), C([]), Concat(V("acc"), T(Q("eq", G(V("path"), "/elapsed"), V("length")), List(V("path")), expansion)), "path"), V("capacity")), "eventIndex", "beam")
    functions[prefix] = {"parameters": ["length", "resolution", "tonic", "harmony", "seed", "capacity", "temperature"],
        "body": L([("rhythms", rhythm_rows), ("reachable", reachable)], T(At(V("reachable"), V("length")),
            Filter(beam, Q("eq", G(V("item"), "/elapsed"), V("length"))), C([])))}


def motif_transform_functions(era, functions, prefix="music"):
    """Apply owned motif relations, preserving event identity and exact clocks."""
    scale, period = era["pitch"]["scale"], era["pitch"]["tuning"]["semitonesPerOctave"]
    define = lambda name, parameters, body: functions.update({prefix + "." + name: {"parameters": parameters, "body": body}})
    pitch = lambda degree: Call("music.pitch", degree, V("tonic"), C(scale), C(period))
    by_degree = lambda degree: Map(V("events"), Merge(V("event"), R(degree=degree, pitch=pitch(degree))), "event")
    transpose = by_degree(Z("add", G(V("event"), "/degree"), G(V("operator"), "/degrees")))
    inversion = by_degree(Z("sub", Z("mul", C(2), G(V("operator"), "/pivotDegree")), G(V("event"), "/degree")))
    delay = Call("music.convert-ticks", G(V("operator"), "/ticks"), C(era["rhythmTicksPerBeat"]), V("resolution"))
    shifted = Z("add", G(V("event"), "/startTick"), delay)
    displacement = Map(V("events"), Merge(V("event"), R(startTick=shifted)), "event")
    all_items = lambda rows, condition, name="item": Q("eq", Len(Filter(rows, condition, name)), Len(rows))
    numerator, denominator = G(V("operator"), "/numerator"), G(V("operator"), "/denominator")
    representable = all_items(V("events"), Both(*(
        Q("eq", Z("rem", Z("mul", G(V("event"), path), numerator), denominator), C(0))
        for path in ("/startTick", "/durationTicks"))), "event")
    augmented = T(Both(Q("gt", numerator, C(0)), Q("gt", denominator, C(0)), representable),
        Map(V("events"), Merge(V("event"), R(
            startTick=Z("div", Z("mul", G(V("event"), "/startTick"), numerator), denominator),
            durationTicks=Z("div", Z("mul", G(V("event"), "/durationTicks"), numerator), denominator))), "event"), C(None))
    indices = G(V("operator"), "/indices")
    valid_indices = Both(Q("gt", Len(indices), C(0)), all_items(indices, Both(
        Q("ge", V("item"), C(0)), Q("lt", V("item"), Len(V("events"))))))
    # An indexed displacement changes only the chosen attacks, not the end
    # of the note or its successors. Keep the original whole-phrase operator
    # when indices are absent. The existing ordered/domain/harmony checks
    # reject an impossible onset, empty gate or invalid target anchor.
    move_anchor = L([("event", At(V("events"), V("eventIndex")))],
        T(Q("in", V("eventIndex"), indices), Merge(V("event"), R(startTick=shifted,
            durationTicks=Z("sub", G(V("event"), "/durationTicks"), delay))), V("event")))
    displacement = T(Q("in", C("indices"), {"op": "keys", "value": V("operator")}),
        T(valid_indices, Map(Range(C(0), Len(V("events"))), move_anchor, "eventIndex"), C(None)), displacement)
    fragment = L([("selected", Map(G(V("operator"), "/indices"), At(V("events"), V("item")))),
        ("origin", G(At(V("selected"), C(0)), "/startTick"))],
        Map(V("selected"), Merge(V("event"), R(startTick=Z("sub", G(V("event"), "/startTick"), V("origin")))), "event"))
    sequence = G(Fold(G(V("operator"), "/indices"), R(elapsed=C(0), events=C([])), L([("event", At(V("events"), V("item")))],
        R(elapsed=Z("add", G(V("acc"), "/elapsed"), G(V("event"), "/durationTicks")),
          events=Concat(G(V("acc"), "/events"), List(Merge(V("event"), R(startTick=G(V("acc"), "/elapsed")))))))), "/events")
    # Changed closure is computed against the actual selected target harmony;
    # it is not an interval copied from the work that supplied the grammar.
    chord_at_event = Filter(V("harmony"), Both(
        Q("le", G(V("item"), "/startTick"), G(V("event"), "/startTick")),
        Q("gt", Z("add", G(V("item"), "/startTick"), G(V("item"), "/durationTicks")), G(V("event"), "/startTick"))))
    closure_interval = Range(G(V("operator"), "/minimumDegree"), Z("add", G(V("operator"), "/maximumDegree"), C(1)))
    closure_candidates = Filter(Map(closure_interval, R(
        degree=V("item"), pitch=pitch(V("item")),
        factors=List(A("abs", A("sub", pitch(V("item")), G(V("event"), "/pitch")))))),
        Q("in", Call("music.class", G(V("item"), "/pitch"), V("tonic"), C(period)), G(V("chord"), "/native/pitchClasses")))
    close_with_chord = L([("chord", At(V("chords"), C(0))), ("candidates", closure_candidates)],
        T(Q("gt", Len(V("candidates")), C(0)),
            L([("chosen", At(Call("music.rank", V("candidates"), C(1)), C(0)))], Merge(V("event"), R(
                degree=G(V("chosen"), "/degree"), pitch=G(V("chosen"), "/pitch"), harmony=G(V("chord"), "/state")))),
            C(None)))
    closure_event = L([("event", At(V("events"), V("eventIndex")))], T(Q("in", V("eventIndex"), indices),
        L([("chords", chord_at_event)], T(Q("eq", Len(V("chords")), C(1)), close_with_chord, C(None))), V("event")))
    closure = L([("closed", Map(Range(C(0), Len(V("events"))), closure_event, "eventIndex"))],
        T(Q("in", C(None), V("closed")), C(None), V("closed")))
    body = Require(C(False), C(None), "unknown-owned-motif-transformation")
    for kind, operation in reversed([("retain", V("events")), ("transpose", transpose), ("invert", inversion), ("displace", displacement),
            ("augment", augmented), ("fragment", T(valid_indices, fragment, C(None))),
            ("resequence", T(valid_indices, sequence, C(None))), ("closure", T(valid_indices, closure, C(None)))]):
        body = T(Q("eq", G(V("operator"), "/kind"), C(kind)), operation, body)
    define("transform", ["events", "operator", "tonic", "resolution", "harmony"], body)
    anchors = Filter(G(V("family"), "/anchors"), Either(
        Both(Q("eq", G(V("anchor"), "/position"), C("first")), Q("eq", V("eventIndex"), C(0))),
        Both(Q("eq", G(V("anchor"), "/position"), C("last")), Q("eq", V("eventIndex"), Z("sub", Len(V("events")), C(1)))),
        Both(Q("eq", G(V("anchor"), "/position"), C("metric")), Q("eq", Z("rem", G(V("event"), "/startTick"),
            Call("music.convert-ticks", G(V("anchor"), "/periodTicks"), C(era["rhythmTicksPerBeat"]), V("resolution"))),
            Call("music.convert-ticks", G(V("anchor"), "/offsetTicks"), C(era["rhythmTicksPerBeat"]), V("resolution"))))), "anchor")
    event_state = L([("event", At(V("events"), V("eventIndex"))), ("anchors", anchors),
        ("chord", At(Filter(V("harmony"), Both(Q("le", G(V("item"), "/startTick"), G(V("event"), "/startTick")),
            Q("gt", Z("add", G(V("item"), "/startTick"), G(V("item"), "/durationTicks")), G(V("event"), "/startTick")))), C(0))),
        ("resolved", Q("in", Call("music.class", G(V("event"), "/pitch"), V("tonic"), C(period)), G(V("chord"), "/native/pitchClasses"))),
        ("metricNumerator", Z("mul", G(V("event"), "/startTick"), C(era["rhythmTicksPerBeat"]))),
        ("metricIndex", Z("div", V("metricNumerator"), V("resolution"))),
        ("metricFraction", A("div", Z("rem", V("metricNumerator"), V("resolution")), V("resolution"))),
        ("metric", G(V("family"), "/metricAccent")),
        ("accent", T(Q("eq", G(V("family"), "/metricGridPolicy"), C("exact")),
            Require(Q("eq", Z("rem", V("metricNumerator"), V("resolution")), C(0)), At(V("metric"), Z("rem", V("metricIndex"), Len(V("metric")))), "exact-owned-metrical-grid"),
            A("add", A("mul", A("sub", C(1.0), V("metricFraction")), At(V("metric"), Z("rem", V("metricIndex"), Len(V("metric"))))),
                A("mul", V("metricFraction"), At(V("metric"), Z("rem", Z("add", V("metricIndex"), C(1)), Len(V("metric"))))))))],
        R(valid=Either(V("resolved"), Q("eq", Len(Filter(V("anchors"), Q("eq", G(V("item"), "/mode"), C("hard")))), C(0))),
          event=Merge(V("event"), R(anchor=Q("gt", Len(V("anchors")), C(0)), harmony=G(V("chord"), "/state"))),
          factors=List(T(Both(Q("gt", Len(V("anchors")), C(0)), {"op": "not", "value": V("resolved")}), G(V("family"), "/factors/unresolvedAnchor"), C(0.0)),
              A("mul", G(V("family"), "/factors/contour"), A("pow", A("sub", G(V("event"), "/degree"),
                  A("add", At(G(V("family"), "/contour"), C(0)), A("mul", A("sub", At(G(V("family"), "/contour"), C(1)), At(G(V("family"), "/contour"), C(0))),
                      A("div", G(V("event"), "/startTick"), V("length"))))), C(2.0))),
              A("mul", G(V("family"), "/factors/syncopation"), V("accent")))))
    define("recheck-motif", ["events", "family", "length", "tonic", "resolution", "harmony"],
        L([("states", Map(Range(C(0), Len(V("events"))), event_state, "eventIndex"))],
            R(valid=Q("eq", Len(Filter(V("states"), G(V("item"), "/valid"))), Len(V("events"))), events=Map(V("states"), G(V("item"), "/event")),
              factors=Fold(V("states"), C([]), Concat(V("acc"), G(V("item"), "/factors"))))))
    # A branch with nonrepresentable clocks, unavailable indices or no target
    # chord tone does not poison other transformations or other feasible forms.
    transformed = Fold(G(V("transformation"), "/steps"), G(V("motif"), "/events"),
        T(Q("eq", V("acc"), C(None)), C(None),
            Call(prefix + ".transform", V("acc"), V("item"), V("tonic"), V("resolution"), V("harmony"))))
    event_domain = Both(Q("ge", G(V("event"), "/startTick"), C(0)),
        Q("gt", G(V("event"), "/durationTicks"), C(0)), Q("le", Z("add", G(V("event"), "/startTick"), G(V("event"), "/durationTicks")), V("length")),
        Q("ge", G(V("event"), "/pitch"), At(G(V("family"), "/tessitura"), C(0))),
        Q("le", G(V("event"), "/pitch"), At(G(V("family"), "/tessitura"), C(1))),
        Either(Q("ne", G(V("family"), "/metricGridPolicy"), C("exact")), Q("eq",
            Z("rem", Z("mul", G(V("event"), "/startTick"), C(era["rhythmTicksPerBeat"])), V("resolution")), C(0))))
    valid_events = Q("eq", Len(Filter(V("events"), event_domain, "event")), Len(V("events")))
    ordered = Q("eq", Len(Filter(Range(C(1), Len(V("events"))), Q("ge", G(At(V("events"), V("item")), "/startTick"),
        Z("add", G(At(V("events"), Z("sub", V("item"), C(1))), "/startTick"), G(At(V("events"), Z("sub", V("item"), C(1))), "/durationTicks"))))),
        T(Q("gt", Len(V("events")), C(0)), Z("sub", Len(V("events")), C(1)), C(0)))
    define("develop", ["motif", "transformations", "family", "length", "tonic", "resolution", "harmony", "seed", "temperature"],
        Fold(V("transformations"), C([]), Concat(V("acc"), L([("events", transformed)],
            T(Both(Q("ne", V("events"), C(None)), Q("gt", Len(V("events")), C(0)), valid_events, ordered), L([
                ("rechecked", Call(prefix + ".recheck-motif", V("events"), V("family"), V("length"), V("tonic"), V("resolution"), V("harmony")))],
                T(G(V("rechecked"), "/valid"), List(R(events=G(V("rechecked"), "/events"), elapsed=V("length"),
                degree=G(At(G(V("rechecked"), "/events"), Z("sub", Len(V("events")), C(1))), "/degree"),
                factors=Concat(G(V("rechecked"), "/factors"), List(Call("music.probability-cost", G(V("transformation"), "/weight"), Fold(V("transformations"), C(0), Z("add", V("acc"), G(V("item"), "/weight")))),
                    Call("music.variation-cost", R(seed=V("seed"), transformation=V("transformation")), V("temperature")))),
                relation=R(source=G(V("motif"), "/identity"), sourceKind=G(V("motif"), "/sourceKind", C("constructed-motif")),
                    transformation=V("transformation"),
                    sourceEvents=G(V("motif"), "/events"), anchorCorrespondence=Map(Filter(G(V("motif"), "/events"), G(V("item"), "/anchor", C(False))), G(V("item"), "/identity"))))), C([]))), C([])))), "transformation"))


def compile_arrangement(era, functions, prefix):
    """Actual integer instrument assignment and constrained polyphonic parts."""
    arrangement = era["arrangement"]
    roles, slots = keyed(arrangement["roles"]), keyed(arrangement["slots"])
    from .knowledge_music_orchestration import compile_performance_functions
    from .knowledge_music_placement import compile_placements, placement_costs
    has_responses = compile_performance_functions(prefix, roles, functions)
    instruments = keyed(arrangement["instruments"])
    role_ids, slot_ids = sorted(roles), sorted(slots)
    if not role_ids or len(role_ids) > len(slot_ids):
        fail("unacquired_arrangement", "Artist arrangement needs actual independent voice roles and sufficient playable slots")
    for instrument_id, instrument in instruments.items():
        _positive_integer(instrument["maximumPolyphony"], instrument_id + ".maximumPolyphony")
        native_slots = [slot for slot in slots.values() if slot["instrument"] == instrument_id]
        if len(native_slots) > instrument["maximumPolyphony"] or len({slot["channel"] for slot in native_slots}) != len(native_slots):
            fail("invalid_arrangement", "Playable slots exceed actual instrument polyphony or duplicate a native channel", instrument=instrument_id)
        for slot in native_slots:
            if not instrument["minimum"] <= slot["minimum"] <= slot["maximum"] <= instrument["maximum"] or not set(slot["articulations"]) <= set(instrument["articulations"]):
                fail("invalid_arrangement", "Native slot exceeds its actual instrument range or articulation capability", instrument=instrument_id)
    if any(slot["instrument"] not in instruments for slot in slots.values()):
        fail("unacquired_arrangement", "An instrument slot references no actual instrument construction")
    for role_id in role_ids:
        role = roles[role_id]
        if role["kind"] not in ("melody", "harmonic") or type(role["minimum"]) is not int or type(role["maximum"]) is not int or role["minimum"] > role["maximum"]:
            fail("invalid_arrangement", "A voice must have its actual role and playable native range", role=role_id)
        if type(role["initialPitch"]) is not int or not role["minimum"] <= role["initialPitch"] <= role["maximum"]:
            fail("invalid_arrangement", "Voice-leading needs an actual initial native pitch", role=role_id)
        for field in ("movementWeight", "centreWeight", "maximumLeap"):
            if finite(role[field]) < 0:
                fail("invalid_arrangement", "Voice costs require their actual nonnegative source weights", role=role_id)
        if role["kind"] == "harmonic":
            _distribution(role["articulations"], role_id + ".articulations")
            _distribution(role["velocities"], role_id + ".velocities")
            if not role["chordToneIndices"] or any(type(value) is not int or value < 0 for value in role["chordToneIndices"]):
                fail("invalid_arrangement", "Harmonic voice must declare its actual chord-tone role", role=role_id)
            if any(not 0 <= finite(row["value"]) <= 1 for row in role["velocities"]):
                fail("invalid_music_dynamics", "Arranged voice velocity exceeds its declared unit interval", role=role_id)
    costs = placement_costs(roles, slots)
    compile_placements(era, functions, prefix)
    source_order = arrangement["voiceOrder"]
    harmonic = [role for role in source_order if roles[role]["kind"] == "harmonic"]
    if len(set(source_order)) != len(source_order) or set(source_order) != set(role_ids):
        fail("invalid_arrangement", "Voice ordering must name each actual role once")
    for rule in arrangement["separation"]:
        if rule["lower"] not in roles or rule["upper"] not in roles or rule["minimum"] < 0 or rule["maximum"] < rule["minimum"]:
            fail("invalid_arrangement", "Register separation requires actual roles and native interval bounds")
    for rule in arrangement["parallelIntervals"]:
        if len(rule["roles"]) != 2 or any(role not in roles for role in rule["roles"]) or rule["mode"] not in ("hard", "soft") or finite(rule["cost"]) < 0:
            fail("invalid_arrangement", "Parallel motion rules require real roles, source scope and costs")
    period = era["pitch"]["tuning"]["semitonesPerOctave"]
    assignment = L([("solution", {"op": "linear.assign", "costs": C(costs)})], R(voices=Map(Range(C(0), C(len(role_ids))),
        R(role=At(C(role_ids), V("item")), slot=At(C(slot_ids), At(G(V("solution"), "/columns"), V("item"))),
          instrument=G(At(C(slots), At(C(slot_ids), At(G(V("solution"), "/columns"), V("item")))), "/instrument"),
          nativeSlot=At(C(slots), At(C(slot_ids), At(G(V("solution"), "/columns"), V("item")))))), optimality=V("solution"), source=C(arrangement)))
    functions[prefix + ".assign"] = {"parameters": [], "body": assignment}
    # Each candidate partial voicing carries its actual per-role pitch map.
    # Register constraints are checked as soon as both endpoints are present.
    optional_key = lambda record, key, fallback=C(None): T(Q("in", key, {"op": "keys", "value": record}), At(record, key), fallback)
    separation = Q("eq", Len(Filter(C(arrangement["separation"]), L([
        ("low", optional_key(V("pitches"), G(V("item"), "/lower"))),
        ("high", optional_key(V("pitches"), G(V("item"), "/upper")))],
        Either(Q("eq", V("low"), C(None)), Q("eq", V("high"), C(None)), Both(
            Q("ge", A("sub", V("high"), V("low")), G(V("item"), "/minimum")),
            Q("le", A("sub", V("high"), V("low")), G(V("item"), "/maximum"))))))), C(len(arrangement["separation"])))
    previous_pitch = optional_key(V("previous"), V("roleID"), G(V("role"), "/initialPitch"))
    role_response = Call(prefix + ".response", V("role"), V("phraseFunction"), G(V("chord"), "/state"))
    role_pitch = L([("pitches", Merge(G(V("partial"), "/pitches"), Obj(List(List(V("roleID"), V("pitch")))))),
        ("prior", optional_key(V("previous"), V("roleID"), G(V("role"), "/initialPitch")))],
        T(Both(separation, Q("le", A("abs", A("sub", V("pitch"), V("prior"))), G(V("role"), "/maximumLeap"))),
            List(R(pitches=V("pitches"), factors=Concat(G(V("partial"), "/factors"), List(
                A("mul", G(V("role"), "/movementWeight"), A("abs", A("sub", V("pitch"), V("prior")))),
                A("mul", G(V("role"), "/centreWeight"), A("abs", A("sub", V("pitch"), G(V("role"), "/preferredPitch")))),
                *([Call(prefix + ".motion-cost", V("roleResponse"), Z("sub", V("pitch"), V("prior")))] if has_responses else []))))), C([])))
    role_candidates = Filter(Range(G(V("role"), "/minimum"), Z("add", G(V("role"), "/maximum"), C(1))),
        Q("in", Call("music.class", V("item"), V("tonic"), C(period)), Map(Filter(G(V("role"), "/chordToneIndices"), Q("lt", V("item"), Len(G(V("chord"), "/native/pitchClasses")))),
            At(G(V("chord"), "/native/pitchClasses"), V("item")))))
    role_step = L([("role", At(C(roles), V("roleID")))] + ([("roleResponse", role_response)] if has_responses else []), T(Q("in", V("phraseFunction"), G(V("role"), "/phraseFunctions")),
        Call("music.rank", Fold(V("beam"), C([]), Concat(V("partials"), Fold(role_candidates, C([]), Concat(V("acc"), role_pitch), "pitch")), "partial", "partials"), V("capacity")), V("beam")))
    melody_at_chord = Filter(V("melody"), Both(Q("lt", G(V("item"), "/startTick"), Z("add", G(V("chord"), "/startTick"), G(V("chord"), "/durationTicks"))),
        Q("gt", Z("add", G(V("item"), "/startTick"), G(V("item"), "/durationTicks")), G(V("chord"), "/startTick"))))
    melody_pitches = Obj(Map(Filter(V("melody"), Both(Q("le", G(V("item"), "/startTick"), G(V("chord"), "/startTick")),
        Q("gt", Z("add", G(V("item"), "/startTick"), G(V("item"), "/durationTicks")), G(V("chord"), "/startTick")))), List(G(V("item"), "/role"), G(V("item"), "/pitch"))))
    voicings = Fold(C(harmonic), List(R(pitches=melody_pitches, factors=C([]))), role_step, "roleID", "beam")
    covered_classes = {"op": "unique", "value": Concat(Map(Filter(Entries(G(V("voicing"), "/pitches")), Q("in", At(V("item"), C(0)), C(harmonic))),
        Call("music.class", At(V("item"), C(1)), V("tonic"), C(period))),
        T(C(arrangement["coverageIncludesMelody"]), Map(melody_at_chord, Call("music.class", G(V("item"), "/pitch"), V("tonic"), C(period))), C([])))}
    coverage = Q("eq", Len(Filter(G(V("chord"), "/native/requiredPitchClasses"), Q("in", V("item"), covered_classes))), Len(G(V("chord"), "/native/requiredPitchClasses")))
    # Check every melody change inside a held chord, not only its onset.
    passing_separation = Q("eq", Len(Filter(melody_at_chord, L([("pitches", Merge(G(V("voicing"), "/pitches"),
        Obj(List(List(G(V("event"), "/role"), G(V("event"), "/pitch"))))))], separation), "event")), Len(melody_at_chord))
    parallel = Map(C(arrangement["parallelIntervals"]), L([
        ("left", At(G(V("rule"), "/roles"), C(0))), ("right", At(G(V("rule"), "/roles"), C(1))),
        ("a", optional_key(G(V("voicing"), "/pitches"), V("left"))), ("b", optional_key(G(V("voicing"), "/pitches"), V("right"))),
        ("oldA", optional_key(V("previous"), V("left"))), ("oldB", optional_key(V("previous"), V("right")))],
        R(rule=V("rule"), violation=Both(Q("ne", V("a"), C(None)), Q("ne", V("b"), C(None)), Q("ne", V("oldA"), C(None)), Q("ne", V("oldB"), C(None)),
            Q("gt", A("mul", A("sub", V("a"), V("oldA")), A("sub", V("b"), V("oldB"))), C(0.0)),
            Q("in", Z("rem", Z("sub", V("b"), V("a")), C(period)), G(V("rule"), "/classes")),
            Q("eq", Z("rem", Z("sub", V("b"), V("a")), C(period)), Z("rem", Z("sub", V("oldB"), V("oldA")), C(period)))))), "rule")
    valid = Both(coverage, passing_separation, Q("ge", Len(Entries(G(V("voicing"), "/pitches"))), C(arrangement["density"]["minimum"])),
        Q("le", Len(Entries(G(V("voicing"), "/pitches"))), C(arrangement["density"]["maximum"])),
        Q("eq", Len(Filter(V("parallel"), Both(G(V("item"), "/violation"), Q("eq", G(V("item"), "/rule/mode"), C("hard"))))), C(0)))
    performed = R(
        articulation=Call("weighted", G(V("role"), "/articulations"), R(seed=V("seed"), role=V("roleID"), chord=V("chord"), field=C("articulation"))),
        velocity=Call("weighted", G(V("role"), "/velocities"), R(seed=V("seed"), role=V("roleID"), chord=V("chord"), field=C("velocity"))))
    if has_responses:
        performed = L([("response", role_response)], T(Q("eq", V("response"), C(None)), performed,
            Call(prefix + ".perform", V("role"), V("response"), Z("sub", At(V("pair"), C(1)), previous_pitch),
                R(seed=V("seed"), role=V("roleID"), chord=V("chord")))))
    events = Map(Filter(Entries(G(V("voicing"), "/pitches")), Q("in", At(V("item"), C(0)), C(harmonic))), L([
        ("roleID", At(V("pair"), C(0))), ("role", At(C(roles), V("roleID")))],
        Merge(R(role=V("roleID"), pitch=At(V("pair"), C(1)), startTick=G(V("chord"), "/startTick"), durationTicks=G(V("chord"), "/durationTicks"),
          harmony=G(V("chord"), "/state"), anchor=C(True)), performed)), "pair")
    functions[prefix + ".voicing"] = {"parameters": ["chord", "melody", "previous", "phraseFunction", "tonic", "seed", "capacity"],
        "body": Fold(voicings, C([]), Concat(V("acc"), L([("parallel", parallel)], T(valid, List(Merge(V("voicing"), R(events=events,
            parallelMotion=V("parallel"), factors=Concat(G(V("voicing"), "/factors"), Map(Filter(V("parallel"), G(V("item"), "/violation")), G(V("item"), "/rule/cost")))))), C([])))), "voicing")}
    return roles


def _native_event_order(functions):
    index = Fold(Range(C(0), Len(V("ordered"))), Len(V("ordered")), T(Both(Q("eq", V("acc"), Len(V("ordered"))),
        Q("lt", G(V("event"), "/startTick"), G(At(V("ordered"), V("item")), "/startTick"))), V("item"), V("acc")))
    inserted = L([("index", index)], Concat(Map(Range(C(0), V("index")), At(V("ordered"), V("item"))), List(V("event")),
        Map(Range(V("index"), Len(V("ordered"))), At(V("ordered"), V("item")))))
    functions["music.event-order"] = {"parameters": ["events"], "body": Fold(V("events"), C([]), inserted, "event", "ordered")}


def compile_originality(prefix, fingerprints, policy, functions):
    """Reject actual salient relative score reuse under owned calibration.

    This is an algorithmic source-comparison result. Acoustic/timbre identity
    and perceptual originality remain independent later evidence obligations.
    """
    if policy["kind"] != "transposition-tempo-relative" or not policy.get("calibration"):
        fail("unacquired_originality_policy", "Artist originality requires an actual calibrated native policy")
    score_sources = []
    for source in fingerprints:
        if source["kind"] != "score":
            continue
        if not source.get("source") or not source.get("events") or not source.get("calibration"):
            fail("unacquired_originality_fingerprint", "A score fingerprint must retain its source and actual calibrated event sequence")
        _positive_integer(source["minimumSalientEvents"], "originality.minimumSalientEvents")
        for field in ("relativePitchTolerance", "relativeDurationTolerance", "relativeOnsetTolerance"):
            if finite(source[field]) < 0:
                fail("invalid_originality_policy", "Relative musical similarity thresholds must be nonnegative", field=field)
        if type(source["maximumMismatches"]) is not int or source["maximumMismatches"] < 0:
            fail("invalid_originality_policy", "A musical similarity mismatch allowance must be a nonnegative integer")
        events = source["events"]
        for index, event in enumerate(events):
            _positive_integer(event["durationTicks"], "fingerprint.durationTicks")
            if type(event["pitch"]) is not int or type(event["startTick"]) is not int or (index and event["startTick"] < events[index - 1]["startTick"]):
                fail("invalid_originality_fingerprint", "Score fingerprint must preserve its actual ordered pitch and clock units")
        for exemption in source["commonRanges"]:
            if not exemption.get("evidence") or not 0 <= exemption["start"] < exemption["end"] <= len(events):
                fail("invalid_originality_calibration", "Common-pattern exemptions require actual bounded source ranges and evidence")
        score_sources.append(deepcopy(source))
    sign = T(Q("eq", V("transform"), C("inversion")), C(-1), C(1))
    candidate_event = At(V("candidate"), Z("add", V("candidateStart"), V("offset")))
    source_event = At(G(V("fingerprint"), "/events"), Z("add", V("sourceStart"), V("offset")))
    match = L([("a", candidate_event), ("b", source_event)], Both(
        Q("le", A("abs", A("sub", Z("sub", G(V("a"), "/pitch"), G(V("candidateFirst"), "/pitch")),
            Z("mul", sign, Z("sub", G(V("b"), "/pitch"), G(V("sourceFirst"), "/pitch"))))), G(V("fingerprint"), "/relativePitchTolerance")),
        Q("le", A("abs", A("sub", A("div", G(V("a"), "/durationTicks"), G(V("candidateFirst"), "/durationTicks")),
            A("div", G(V("b"), "/durationTicks"), G(V("sourceFirst"), "/durationTicks")))), G(V("fingerprint"), "/relativeDurationTolerance")),
        Q("le", A("abs", A("sub", A("div", Z("sub", G(V("a"), "/startTick"), G(V("candidateFirst"), "/startTick")), G(V("candidateFirst"), "/durationTicks")),
            A("div", Z("sub", G(V("b"), "/startTick"), G(V("sourceFirst"), "/startTick")), G(V("sourceFirst"), "/durationTicks")))), G(V("fingerprint"), "/relativeOnsetTolerance"))))
    common = Q("gt", Len(Filter(G(V("fingerprint"), "/commonRanges"), Both(Q("le", G(V("item"), "/start"), V("sourceStart")),
        Q("ge", G(V("item"), "/end"), Z("add", V("sourceStart"), Z("add", V("offset"), C(1))))))), C(0))
    prefix_scan = Fold(Range(C(0), V("maximumLength")), R(mismatches=C(0), longest=C(0), stop=C(False)),
        T(G(V("scan"), "/stop"), V("scan"), L([("mismatches", Z("add", G(V("scan"), "/mismatches"), T(match, C(0), C(1))))],
            R(mismatches=V("mismatches"), stop=Q("gt", V("mismatches"), G(V("fingerprint"), "/maximumMismatches")),
              longest=T(Both(Q("le", V("mismatches"), G(V("fingerprint"), "/maximumMismatches")), {"op": "not", "value": common}),
                Z("add", V("offset"), C(1)), G(V("scan"), "/longest"))))), "offset", "scan")
    alignment = L([("candidateFirst", At(V("candidate"), V("candidateStart"))),
        ("sourceFirst", At(G(V("fingerprint"), "/events"), V("sourceStart"))),
        ("candidateRemaining", Z("sub", Len(V("candidate")), V("candidateStart"))),
        ("sourceRemaining", Z("sub", Len(G(V("fingerprint"), "/events")), V("sourceStart"))),
        ("maximumLength", T(Q("lt", V("candidateRemaining"), V("sourceRemaining")), V("candidateRemaining"), V("sourceRemaining"))),
        ("scan", prefix_scan)], T(Q("ge", G(V("scan"), "/longest"), G(V("fingerprint"), "/minimumSalientEvents")),
            List(R(source=G(V("fingerprint"), "/source"), fingerprint=G(V("fingerprint"), "/id"), sourceStart=V("sourceStart"),
                candidateStart=V("candidateStart"), events=G(V("scan"), "/longest"), transformation=V("transform"), calibration=G(V("fingerprint"), "/calibration"))), C([])))
    comparisons = Fold(C(score_sources), C([]), Concat(V("sources"), L([
        ("candidate", Call("music.event-order", Filter(V("events"), Q("eq", G(V("item"), "/role"), G(V("fingerprint"), "/role")))))],
        Fold(Range(C(0), Len(V("candidate"))), C([]), Concat(V("candidateMatches"), Fold(Range(C(0), Len(G(V("fingerprint"), "/events"))), C([]),
            Concat(V("sourceMatches"), Fold(G(V("fingerprint"), "/transformations"), C([]), Concat(V("acc"), alignment), "transform")), "sourceStart", "sourceMatches")),
            "candidateStart", "candidateMatches"))), "fingerprint", "sources")
    for source in score_sources:
        if not source["transformations"] or any(value not in ("transposition", "inversion") for value in source["transformations"]):
            fail("invalid_originality_policy", "Score similarity transformation scope must be explicitly supported")
    functions[prefix + ".originality"] = {"parameters": ["events"], "body": L([("matches", comparisons)],
        R(clear=Q("eq", Len(V("matches")), C(0)), matches=V("matches"), scoreSources=C([source["source"] for source in score_sources]),
          calibration=C(policy["calibration"]), acousticFingerprints=C([source for source in fingerprints if source["kind"] != "score"]),
          acousticComparison=C("required-after-signal-realization"), perceptualOriginality=C("unverified")))}


def compile_development_material(era_id, era, functions):
    """Admit an unfamiliar caller motif in the selected era's pitch system."""
    construction = era["construction"]
    families = keyed(construction["motifFamilies"])
    pairs = sorted({(m["key"], m["family"])
        for grammar in keyed(construction["phraseGrammars"]).values()
        for phrase in keyed(grammar["states"]).values()
        for m in [phrase["material"]] if m["mode"] != "introduce"})
    reference = I("/motif")
    resolution, rows = G(reference, "/ticksPerBeat"), G(reference, "/events")
    family_id, key = G(reference, "/family"), G(reference, "/key")
    clock = I("/ticksPerBeat")
    period = era["pitch"]["tuning"]["semitonesPerOctave"]
    family, note = V("family"), V("sourceNote")
    source_identity = {"op": "digest", "domain": "artist-user-motif/v1", "value": reference}
    degree, start, duration = (Z("add", G(note, "/" + field), C(0)) for field in ("degree", "startTick", "durationTicks"))
    clock_fit = lambda value: Q("eq", Z("rem", Z("mul", value, clock), resolution), C(0))
    valid_row = Both(Q("ge", start, C(0)), Q("gt", duration, C(0)),
        clock_fit(start), clock_fit(duration), Q("in", G(note, "/anchor"), C([True, False])))
    row_identity = {"op": "digest", "domain": "artist-user-motif-event/v1",
        "value": R(motif=V("sourceID"), index=V("index"))}
    live_seed = lambda field: R(seed=I("/seed"), source=V("sourceID"), index=V("index"), field=C(field))
    mapped = Map(rows, R(identity=row_identity, degree=degree,
        pitch=Call("music.pitch", degree, I("/tonic"), C(era["pitch"]["scale"]), C(period)),
        startTick=Call("music.convert-ticks", start, resolution, clock),
        durationTicks=Call("music.convert-ticks", duration, resolution, clock),
        role=G(family, "/role"), anchor=G(note, "/anchor"),
        articulation=Call("weighted", G(family, "/articulations"), live_seed("articulation")),
        velocity=Call("weighted", G(family, "/velocities"), live_seed("velocity"))), "sourceNote")
    preceding = At(rows, Z("sub", V("item"), C(1)))
    ordered = Q("eq", Len(Filter(Range(C(1), Len(rows)),
        Q("ge", G(At(rows, V("item")), "/startTick"), Z("add", G(preceding, "/startTick"), G(preceding, "/durationTicks"))))),
        Z("sub", Len(rows), C(1)))
    function = "artist." + era_id + ".admit-motif"
    functions[function] = {"parameters": [], "body": Require(Q("in", List(key, family_id), C([list(pair) for pair in pairs])),
        L([("family", At(C(families), family_id))], Require(Both(
            Q("gt", Z("add", resolution, C(0)), C(0)), Q("gt", Len(rows), C(0)),
            Q("le", Len(rows), G(family, "/maximumEvents")),
            Q("eq", Len(Filter(rows, valid_row, "sourceNote")), Len(rows)), ordered),
            L([("sourceID", source_identity)], R(identity=V("sourceID"), family=family_id, key=key,
                ticksPerBeat=clock, events=mapped, sourceKind=C("caller-supplied-motif"))),
            "bounded-ordered-caller-motif-with-lossless-native-clock")),
        "caller-motif-requires-an-actual-era-development-key-and-family")}
    return Call(function)


def compile_era_material(era_id, era, functions, fingerprints, originality_policy, *, attempt=False, supplied_motif=False):
    """Compose the complete actual harmonic/motivic/arrangement event graph.

    The source is an acquired factor grammar, not a list of existing phrases.
    Native evidence motifs are never used as production seeds. Only the
    explicit development operation can bind independently supplied material.
    """
    construction = era["construction"]
    search = construction["search"]
    capacity = _positive_integer(search["beamWidth"], "construction.search.beamWidth")
    temperature = finite(search["temperature"])
    if temperature < 0:
        fail("invalid_musical_domain", "Artist exploration temperature cannot be negative")
    functions.update(musical_math())
    _native_event_order(functions)
    prefix = "artist." + era_id
    compile_originality(prefix, fingerprints, originality_policy, functions)
    phrase_grammars = keyed(construction["phraseGrammars"])
    harmony_grammars = keyed(construction["harmonyGrammars"])
    families = keyed(construction["motifFamilies"])
    roles = compile_arrangement(era, functions, prefix)
    from .knowledge_music_placement import event_placement
    from .knowledge_music_vocal import vocal_treatments
    vocal_treatment = vocal_treatments(era, roles)
    section_placement = era["arrangement"].get("sectionPlacementLearning") is not None
    motif_transform_functions(era, functions, prefix)
    resolution = era["rhythmTicksPerBeat"]
    for grammar_id, grammar in phrase_grammars.items():
        compile_sequence(prefix + ".phrase." + grammar_id, grammar, resolution, functions)
        for state in keyed(grammar["states"]).values():
            if state["harmonyGrammar"] not in harmony_grammars or state["material"]["family"] not in families:
                fail("invalid_musical_grammar", "A phrase must bind actual harmonic and motif construction", era=era_id)
            material = state["material"]
            if material["mode"] not in ("introduce", "develop", "develop-or-introduce") or not material["key"]:
                fail("invalid_musical_grammar", "Motif development requires its declared native relation", era=era_id)
            if material["mode"] != "introduce":
                _distribution([{ "value": index, "weight": transform["weight"] } for index, transform in enumerate(material["transformations"])], "motif.transformations")
                for transform in material["transformations"]:
                    if not transform["steps"] or any(step["kind"] not in ("retain", "transpose", "invert", "displace", "augment", "fragment", "resequence", "closure") for step in transform["steps"]):
                        fail("invalid_motif_relation", "A motif transformation must contain actual supported native operators")
                    for operator in transform["steps"]:
                        if operator["kind"] == "displace" and "indices" in operator:
                            targets = operator["indices"]
                            if (type(operator.get("ticks")) is not int or not isinstance(targets, list) or not targets
                                    or any(type(index) is not int or index < 0 for index in targets)
                                    or len(set(targets)) != len(targets)):
                                fail("invalid_motif_relation", "Indexed displacement needs integral timing and distinct native anchors")
    period = era["pitch"]["tuning"]["semitonesPerOctave"]
    for grammar_id, grammar in harmony_grammars.items():
        compile_sequence(prefix + ".harmony." + grammar_id, grammar, resolution, functions)
        for state in keyed(grammar["states"]).values():
            if not state["pitchClasses"] or any(type(value) is not int or not 0 <= value < period for value in state["pitchClasses"]):
                fail("invalid_harmonic_grammar", "Native harmonic tones must use the era's exact pitch-period domain")
            if not set(state["requiredPitchClasses"]) <= set(state["pitchClasses"]):
                fail("invalid_harmonic_grammar", "Required harmonic tones must belong to the actual selected chord")
    for family_id, family in families.items():
        if family["role"] not in roles or roles[family["role"]]["kind"] != "melody":
            fail("invalid_motif_role", "Native motif must bind an actual melodic voice", family=family_id)
        role = roles[family["role"]]
        if family["metricGridPolicy"] not in ("exact", "piecewise-linear"):
            fail("invalid_music_metric", "Motif transformation must retain its explicit metric interpolation policy", family=family_id)
        if not role["minimum"] <= family["tessitura"][0] <= family["tessitura"][1] <= role["maximum"] or not {row["value"] for row in family["articulations"]} <= {row["value"] for row in role["articulations"]}:
            fail("invalid_motif_role", "Motif construction exceeds its actual playable role range or articulation", family=family_id)
        _motif_functions(prefix + ".motif." + family_id, family, era, functions)
    for state in keyed(era["form"]["states"]).values():
        if state["phraseGrammar"] not in phrase_grammars:
            fail("invalid_musical_grammar", "A form section has no actual phrase grammar", era=era_id)

    def dispatch(identities, selected, name, args):
        result = Require(C(False), C(None), "unknown-owned-musical-grammar")
        for identity in reversed(sorted(identities)):
            result = T(Q("eq", selected, C(identity)), Call(prefix + "." + name + "." + identity, *args), result)
        return result

    harmony_options = dispatch(harmony_grammars, G(V("phrase"), "/native/harmonyGrammar"), "harmony", [
        G(V("phrase"), "/durationTicks"), V("resolution"), R(seed=V("seed"), phrase=V("phrase"), field=C("harmony")), V("capacity"), C(temperature)])
    new_material = dispatch(families, G(V("material"), "/family"), "motif", [G(V("phrase"), "/durationTicks"), V("resolution"), V("tonic"),
        G(V("harmony"), "/segments"), R(seed=V("seed"), phrase=V("phrase"), harmony=G(V("harmony"), "/segments")), V("capacity"), C(temperature)])
    def develop(source):
        return Call(prefix + ".develop", source, G(V("material"), "/transformations"), V("family"),
            G(V("phrase"), "/durationTicks"), V("tonic"), V("resolution"), G(V("harmony"), "/segments"),
            R(seed=V("seed"), phrase=V("phrase")), C(temperature))
    developed = develop(At(G(V("score"), "/library"), G(V("material"), "/key")))
    has_prior = Q("in", G(V("material"), "/key"), {"op": "keys", "value": G(V("score"), "/library")})
    materials = T(Q("eq", G(V("material"), "/mode"), C("introduce")), new_material,
        T(has_prior, developed, T(Q("eq", G(V("material"), "/mode"), C("develop-or-introduce")), new_material, C([]))))
    if supplied_motif:
        reference = G(V("score"), "/pendingMotif")
        matches_reference = Both(Q("ne", reference, C(None)), Q("ne", G(V("material"), "/mode"), C("introduce")),
            Q("eq", G(reference, "/key"), G(V("material"), "/key")), Q("eq", G(reference, "/family"), G(V("material"), "/family")))
        materials = T(matches_reference, develop(reference), materials)
    voicing_step = Call("music.rank", Fold(V("voicingBeam"), C([]), Concat(V("acc"), Map(Call(prefix + ".voicing", V("chord"),
        G(V("motif"), "/events"), G(V("voicingState"), "/lastPitches"), G(V("phrase"), "/native/function"), V("tonic"),
        R(seed=V("seed"), phrase=V("phrase"), chord=V("chord")), V("capacity")),
        R(lastPitches=Merge(G(V("voicingState"), "/lastPitches"), G(V("voicing"), "/pitches")),
          events=Concat(G(V("voicingState"), "/events"), G(V("voicing"), "/events")),
          factors=Concat(G(V("voicingState"), "/factors"), G(V("voicing"), "/factors")),
          chords=Concat(G(V("voicingState"), "/chords"), List(Merge(V("chord"), R(voicing=G(V("voicing"), "/pitches"), parallelMotion=G(V("voicing"), "/parallelMotion")))))),
        "voicing")), "voicingState"), V("capacity"))
    arranged = Fold(G(V("harmony"), "/segments"), List(R(lastPitches=G(V("score"), "/lastPitches"), events=C([]), factors=C([]), chords=C([]))),
        voicing_step, "chord", "voicingBeam")
    event_id = {"op": "digest", "domain": "artist-native-event/v1", "value": R(seed=V("seed"), era=C(era_id),
        section=G(V("section"), "/startBar"), phrase=G(V("phrase"), "/startTick"), event=V("event"), index=V("index"))}
    relative_events = Map(G(V("motif"), "/events"), Merge(V("event"), R(identity=event_id, derivedFrom=G(V("event"), "/identity", C(None)))), "event")
    absolute_events = Map(Concat(V("relativeEvents"), G(V("arranged"), "/events")), Merge(V("event"), R(identity=G(V("event"), "/identity", event_id),
        startTick=Z("add", G(V("event"), "/startTick"), V("start")), section=G(V("section"), "/state"), phrase=V("phraseID"))), "event")
    motif_id = {"op": "digest", "domain": "artist-native-motif/v1", "value": R(seed=V("seed"), era=C(era_id), start=V("start"),
        family=G(V("material"), "/family"), events=V("relativeEvents"))}
    phrase_id = {"op": "digest", "domain": "artist-native-phrase/v1", "value": R(seed=V("seed"), era=C(era_id), start=V("start"), native=V("phrase"))}
    phrase_result = L([("start", Z("add", Z("mul", Z("mul", G(V("section"), "/startBar"), C(era["metre"]["beatsPerBar"])), V("resolution")), G(V("phrase"), "/startTick"))),
        ("relativeEvents", relative_events), ("motifID", motif_id), ("phraseID", phrase_id),
        ("motifRecord", R(identity=V("motifID"), family=G(V("material"), "/family"), events=V("relativeEvents"),
            ticksPerBeat=V("resolution"), durationTicks=G(V("phrase"), "/durationTicks"), relation=G(V("motif"), "/relation", C(None)),
            eventCorrespondence=Map(Filter(V("relativeEvents"), Q("ne", G(V("item"), "/derivedFrom"), C(None))),
                R(source=G(V("item"), "/derivedFrom"), target=G(V("item"), "/identity")))))],
        Merge(V("score"), R(events=Concat(G(V("score"), "/events"), absolute_events),
            **({"pendingMotif": T(matches_reference, C(None), reference)} if supplied_motif else {}),
            library=Merge(G(V("score"), "/library"), Obj(List(List(G(V("material"), "/key"), V("motifRecord"))))),
            motifs=Concat(G(V("score"), "/motifs"), List(V("motifRecord"))),
            lastPitches=Merge(G(V("arranged"), "/lastPitches"), Obj(List(List(G(V("family"), "/role"),
                G(At(V("relativeEvents"), Z("sub", Len(V("relativeEvents")), C(1))), "/pitch"))))),
            factors=Concat(G(V("score"), "/factors"), G(V("harmony"), "/factors"), G(V("motif"), "/factors"), G(V("arranged"), "/factors")),
            currentPhrases=Concat(G(V("score"), "/currentPhrases"), List(Merge(V("phrase"), R(identity=V("phraseID"), startTick=V("start"), motif=V("motifID"),
                harmony=Map(G(V("arranged"), "/chords"), Merge(V("item"), R(startTick=Z("add", G(V("item"), "/startTick"), V("start"))))))))))))
    phrase_body = L([("material", G(V("phrase"), "/native/material")), ("family", At(C(families), G(V("material"), "/family")))],
        Call("music.rank", Fold(harmony_options, C([]), Concat(V("harmonicCandidates"),
            Fold(materials, C([]), Concat(V("motifCandidates"), Map(arranged, phrase_result, "arranged")), "motif", "motifCandidates")), "harmony", "harmonicCandidates"), V("capacity")))
    functions[prefix + ".phrase-material"] = {"parameters": ["score", "section", "phrase", "resolution", "tonic", "seed", "capacity"], "body": phrase_body}
    phrase_options = dispatch(phrase_grammars, G(At(C(keyed(era["form"]["states"])), G(V("section"), "/state")), "/phraseGrammar"), "phrase", [
        Z("mul", Z("mul", G(V("section"), "/bars"), C(era["metre"]["beatsPerBar"])), V("resolution")), V("resolution"),
        R(seed=V("seed"), section=V("section")), V("capacity"), C(temperature)])
    section_phrases = Fold(G(V("phrasePlan"), "/segments"), List(Merge(V("score"), R(currentPhrases=C([])))),
        Call("music.rank", Fold(V("sectionBeam"), C([]), Concat(V("acc"), Call(prefix + ".phrase-material", V("partialScore"), V("section"), V("phrase"),
            V("resolution"), V("tonic"), V("seed"), V("capacity"))), "partialScore"), V("capacity")), "phrase", "sectionBeam")
    section_body = Call("music.rank", Fold(phrase_options, C([]), Concat(V("acc"), Map(section_phrases,
        Merge(V("partialScore"), R(sections=Concat(G(V("partialScore"), "/sections"), List(Merge(V("section"), R(phrases=G(V("partialScore"), "/currentPhrases"))))),
            factors=Concat(G(V("partialScore"), "/factors"), G(V("phrasePlan"), "/factors")))), "partialScore")), "phrasePlan"), V("capacity"))
    functions[prefix + ".section-material"] = {"parameters": ["score", "section", "resolution", "tonic", "seed", "capacity"], "body": section_body}
    admission = compile_development_material(era_id, era, functions) if supplied_motif else C(None)
    beam = Fold(G(V("form"), "/sections"), List(R(sections=C([]), events=C([]), library=C({}), motifs=C([]),
        **({"pendingMotif": admission} if supplied_motif else {}),
        lastPitches=C({role: value["initialPitch"] for role, value in roles.items()}), factors=C([]), currentPhrases=C([]))),
        Call("music.rank", Fold(V("scoreBeam"), C([]), Concat(V("acc"), Call(prefix + ".section-material", V("partialScore"), V("section"),
            I("/ticksPerBeat"), I("/tonic"), V("seed"), V("capacity"))), "partialScore"), V("capacity")), "section", "scoreBeam")
    accepted = Fold(V("rawBeam"), C([]), Concat(V("acc"), L([("originality", Call(prefix + ".originality", G(V("composition"), "/events")))],
        T(G(V("originality"), "/clear"), List(Merge(V("composition"), R(originality=V("originality")))), C([])))), "composition")
    chosen_events = Call("music.event-order", G(V("selected"), "/events"))
    placement_state = []
    if section_placement:
        placement_state = [("placementResolution", I("/ticksPerBeat")),
            ("sectionPlacements", Call(prefix + ".form-instrument-assignments", G(V("selected"), "/sections")))]
        chosen_events = Map(chosen_events, Merge(V("placementEvent"), R(
            instrumentPlacement=event_placement(era, V("sectionPlacements")))), "placementEvent")
    score = L([("selected", At(V("compositions"), C(0))), *placement_state], R(events=chosen_events, sections=G(V("selected"), "/sections"),
            arrangement=Merge(V("assignment"), R(motifs=G(V("selected"), "/motifs"), factorSum={"op": "numeric.sum", "values": G(V("selected"), "/factors")},
                search=R(algorithm=C("owned-hierarchical-semi-Markov-factor-beam"), beamWidth=V("capacity"), globalOptimumClaimed=C(False)),
                originality=G(V("selected"), "/originality"), signalChainsRealized=C(False),
                **({"sectionPlacements": V("sectionPlacements")} if section_placement else {}),
                **({"vocalTreatment": C(vocal_treatment)} if vocal_treatment else {})))))
    from_form = Filter(beam, Q("eq", G(V("item"), "/pendingMotif"), C(None))) if supplied_motif else beam
    result = L([("assignment", Call(prefix + ".assign")), ("rawBeam", from_form), ("compositions", accepted)],
        R(found=Q("gt", Len(V("compositions")), C(0)), score=T(Q("gt", Len(V("compositions")), C(0)), score, C(None)),
            candidatesBeforeOriginality=Len(V("rawBeam")), candidatesAfterOriginality=Len(V("compositions")),
            reason=T(Q("eq", Len(V("rawBeam")), C(0)),
                C("bounded-phrase-harmony-supplied-motif-arrangement-search" if supplied_motif else "bounded-phrase-harmony-motif-arrangement-search"),
                C("score-originality-exclusion")),
            globalMaterialInfeasibilityProved=C(False)))
    functions[prefix + ".material-attempt"] = {"parameters": ["form", "seed", "capacity"], "body": result}
    if attempt:
        return prefix + ".material-attempt"
    return L([("attempt", Call(prefix + ".material-attempt", V("form"), I("/seed"), C(capacity)))],
        Require(G(V("attempt"), "/found"), G(V("attempt"), "/score"), "bounded-musical-search-has-no-complete-feasible-and-score-original-construction"))


def compile_whole_form_search(era_id, era, functions, material_operation, *, authenticated_task=False):
    """Repair complete original scores by backtracking the actual form DAG.

    The first form retains conditional weighted sampling. Failed phrase,
    harmonic, motivic, arrangement or originality constructions are retried
    under the file's declared widening schedule, then another distinct legal
    form is explored. No failed bounded beam proves musical impossibility.
    """
    policy = era["construction"]["search"]["formSearch"]
    for field in ("maximumBranches", "maximumCandidates", "maximumFrontierStates"):
        _positive_integer(policy[field], "formSearch." + field)
    widths = policy["beamWidths"]
    if not widths or any(type(value) is not int or value <= 0 for value in widths) or any(b <= a for a, b in zip(widths, widths[1:])) \
            or widths[0] != era["construction"]["search"]["beamWidth"]:
        fail("invalid_musical_repair", "Whole-score repair needs its actual strictly widening material search schedule")
    temperature = finite(policy["priorityTemperature"])
    if temperature < 0:
        fail("invalid_musical_repair", "Whole-form search variation cannot have negative temperature")
    prefix = "artist." + era_id + ".repair"
    context_digest = {"op": "digest", "domain": "artist-owned-whole-form-task/v1", "value": R(
        era=C(era_id), nativeEra=C(era), bars=I("/bars"), tonic=I("/tonic"), ticksPerBeat=I("/ticksPerBeat"), seed=I("/seed"))}
    graph = compile_form(era_id, era["form"], functions, retain_graph=True)
    form_digest = lambda form: {"op": "digest", "domain": "artist-complete-native-form/v1", "value": G(form, "/sections")}
    trial_seed = R(seed=V("seed"), form=form_digest(V("form")), beamWidth=V("width"), purpose=C("whole-score-repair"))
    attempt = L([("trialSeed", trial_seed), ("result", Call(material_operation, V("form"), V("trialSeed"), V("width")))],
        R(score=G(V("result"), "/score"), attempts=Concat(G(V("state"), "/attempts"), List(R(
            beamWidth=V("width"), seed=V("trialSeed"), found=G(V("result"), "/found"),
            candidatesBeforeOriginality=G(V("result"), "/candidatesBeforeOriginality"), candidatesAfterOriginality=G(V("result"), "/candidatesAfterOriginality"),
            reason=G(V("result"), "/reason"), globalMaterialInfeasibilityProved=C(False))))))
    functions[prefix + ".try-form"] = {"parameters": ["form", "seed"], "body": Fold(C(widths), R(score=C(None), attempts=C([])),
        T(Q("ne", G(V("state"), "/score"), C(None)), V("state"), attempt), "width", "state")}
    priority = lambda node, suffix, sections: A("add", A("neg", A("add", G(node, "/logMass"), suffix)),
        Call("music.variation-cost", R(seed=I("/seed"), era=C(era_id), node=G(node, "/key"), sections=sections, purpose=C("form-frontier")), C(temperature)))
    initial_frontier = Map(G(V("formGraph"), "/endings"), R(node=G(V("item"), "/key"), sections=C([]), suffixLogWeight=C(0.0),
        priority=priority(V("item"), C(0.0), C([]))))
    first = R(sections=G(V("formGraph"), "/sections"))
    first_trial = Call(prefix + ".try-form", V("firstForm"), I("/seed"))
    initial = R(selected=G(V("firstTrial"), "/score"), winningForm=T(Q("ne", G(V("firstTrial"), "/score"), C(None)), V("firstForm"), C(None)),
        frontier=V("frontier"), seenForms=List(form_digest(V("firstForm"))), candidates=C(1), stageCandidates=C(1), branches=C(0),
        attempts=List(R(form=V("firstForm"), digest=form_digest(V("firstForm")), construction=G(V("firstTrial"), "/attempts"))),
        resourceLimit=T(Q("gt", Len(V("frontier")), C(policy["maximumFrontierStates"])), C("frontier-capacity"), C(None)))
    tail = Map(Range(C(1), Len(V("ordered"))), At(V("ordered"), V("item")))
    completed = R(sections=Map(G(V("path"), "/sections"), Merge(V("item"), R(ordinal=V("index")))))
    explored = Merge(V("state"), R(frontier=V("tail"), branches=Z("add", G(V("state"), "/branches"), C(1))))
    try_completed = L([("form", completed), ("digest", form_digest(V("form")))],
        T(Q("in", V("digest"), G(V("state"), "/seenForms")), explored,
            T(Q("ge", G(V("state"), "/stageCandidates"), C(policy["maximumCandidates"])), Merge(V("state"), R(resourceLimit=C("complete-form-candidate-capacity"))),
                L([("trial", Call(prefix + ".try-form", V("form"), I("/seed")))], Merge(explored,
                    R(selected=G(V("trial"), "/score"), winningForm=T(Q("ne", G(V("trial"), "/score"), C(None)), V("form"), C(None)),
                        seenForms=Concat(G(V("state"), "/seenForms"), List(V("digest"))), candidates=Z("add", G(V("state"), "/candidates"), C(1)),
                        stageCandidates=Z("add", G(V("state"), "/stageCandidates"), C(1)),
                        attempts=Concat(G(V("state"), "/attempts"), List(R(form=V("form"), digest=V("digest"), construction=G(V("trial"), "/attempts"))))))))))
    children = Map(G(V("node"), "/parents"), L([
        ("parent", At(Filter(G(V("graph"), "/nodes"), Q("eq", G(V("item"), "/key"), G(V("edge"), "/fromKey"))), C(0))),
        ("sections", Concat(List(Merge(G(V("edge"), "/choice"), R(startBar=G(V("parent"), "/elapsed")))), G(V("path"), "/sections"))),
        ("suffix", A("add", G(V("path"), "/suffixLogWeight"), G(V("edge"), "/choice/logWeight")))],
        R(node=G(V("parent"), "/key"), sections=V("sections"), suffixLogWeight=V("suffix"), priority=priority(V("parent"), V("suffix"), V("sections")))), "edge")
    expand = L([("children", children), ("frontier", Concat(V("tail"), V("children")))],
        T(Q("gt", Len(V("frontier")), C(policy["maximumFrontierStates"])), Merge(V("state"), R(resourceLimit=C("frontier-capacity"))),
            Merge(explored, R(frontier=V("frontier")))))
    step = L([("ordered", {"op": "sort", "order": "numeric", "value": G(V("state"), "/frontier"), "key": G(V("item"), "/priority")}),
        ("path", At(V("ordered"), C(0))), ("tail", tail),
        ("node", At(Filter(G(V("graph"), "/nodes"), Q("eq", G(V("item"), "/key"), G(V("path"), "/node"))), C(0)))],
        T(Q("eq", G(V("node"), "/elapsed"), C(0)), try_completed, expand))
    functions[prefix + ".advance"] = {"parameters": ["graph", "state"], "body": step}
    condition = Both(Q("eq", G(V("state"), "/selected"), C(None)), Q("gt", Len(G(V("state"), "/frontier")), C(0)),
        Q("eq", G(V("state"), "/resourceLimit"), C(None)))
    loop = {"op": "iterate", "initial": V("initial"), "condition": condition, "body": Call(prefix + ".advance", V("formGraph"), V("state")),
        "maximum": C(policy["maximumBranches"]), "stateName": "state", "indexName": "branch"}
    exhausted = Q("eq", Len(G(V("state"), "/frontier")), C(0))
    finished = Either(Q("ne", G(V("state"), "/selected"), C(None)), exhausted)
    final = L([("state", G(V("loop"), "/state"))], R(found=Q("ne", G(V("state"), "/selected"), C(None)), score=G(V("state"), "/selected"),
        winningForm=G(V("state"), "/winningForm"), attempts=G(V("state"), "/attempts"), candidates=G(V("state"), "/candidates"), branches=G(V("state"), "/branches"),
        wholeFormGraphExhausted=exhausted, globalMaterialInfeasibilityProved=C(False),
        resourceLimit=T(G(V("loop"), "/complete"), G(V("state"), "/resourceLimit"), C("form-branch-capacity")),
        frontier=G(V("state"), "/frontier"), seenForms=G(V("state"), "/seenForms"), retainedFormStates=G(V("formGraph"), "/retainedStates"),
        sourcePolicy=C(policy), scope=C("whole-score-native-construction-and-repair"),
        continuation=T(finished, C(None), R(context=context_digest, state=V("state"),
            coverage=C("authenticated-durable-task-state" if authenticated_task else "requires-authorized-pinned-task-state")))))
    if authenticated_task:
        fresh = Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0))
        first_trial = T(fresh, first_trial, C(None))
        initial = T(fresh, initial, L([("retained", G(V("taskContext"), "/continuation"))],
            Require(Q("eq", G(V("retained"), "/context"), context_digest), Merge(G(V("retained"), "/state"),
                R(stageCandidates=C(0), resourceLimit=T(Q("eq", G(V("retained"), "/state/resourceLimit"), C("frontier-capacity")),
                    C("frontier-capacity"), C(None)))), "authenticated-Artist-whole-form-frontier")))
    return L([("formGraph", graph), ("firstForm", first), ("firstTrial", first_trial), ("frontier", initial_frontier),
        ("initial", initial), ("loop", loop)], final)


def fit_artist_native_structure(examples, era_id, era, *, budget, selection=()):
    """Fit actual phrase, harmony, motif and voice factors from aligned evidence.

    A source annotation is already a native acquired observation, with its own
    uncertainty. Unknown functions/chords are not silently assigned to an old
    state. The owned perceptual acquisition model must establish any genuinely
    new scope before it can enter this file's construction grammar.
    """
    result = deepcopy(era)
    construction = result["construction"]
    phrase_grammars = keyed(construction["phraseGrammars"])
    harmony_grammars = keyed(construction["harmonyGrammars"])
    families = keyed(construction["motifFamilies"])
    phrase_counts, harmony_counts = {}, {}
    development_counts = defaultdict(dict)
    motif_counts = defaultdict(lambda: {"rhythms": Counter(), "intervals": Counter(), "initialDegrees": Counter(),
        "articulations": Counter(), "velocities": Counter(), "relations": []})
    role_counts = defaultdict(lambda: {"movement": [], "pitches": [], "articulations": Counter(), "velocities": Counter()})
    lineage = []

    def observe_sequence(collection, grammar_id, grammar, segments, weight):
        states = keyed(grammar["states"])
        if not segments:
            fail("incomplete_artist_alignment", "A native phrase/harmonic sequence cannot be inferred from absent events")
        counter = collection.setdefault(grammar_id, {"start": Counter(), "ends": Counter(), "durations": defaultdict(Counter), "next": defaultdict(Counter)})
        previous = None
        end = None
        for segment in segments:
            state = segment["function"]
            if state not in states:
                fail("unacquired_music_scope", "An observed function needs its own actual acquired native state", grammar=grammar_id, function=state)
            if end is not None and segment["startTick"] != end:
                fail("incomplete_artist_alignment", "Observed native sequence has an unrepresented gap or overlap", grammar=grammar_id)
            duration = _positive_integer(segment["durationTicks"], "observation.durationTicks")
            end = segment["startTick"] + duration
            if previous is None:
                counter["start"][state] += weight
            else:
                counter["next"][previous][state] += weight
            counter["durations"][state][duration] += weight
            previous = state
        counter["ends"][previous] += weight

    for example in examples:
        if example["era"] != era_id:
            continue
        if not example.get("source") or not example.get("audio") or example.get("ticksPerBeat") != result["rhythmTicksPerBeat"] or example.get("metre") != result["metre"]:
            fail("incompatible_artist_evidence", "Native musical acquisition must retain actual source, audio and clock scope", era=era_id)
        if example.get("partition") != "fit":
            fail("evidence_partition_violation", "Held-out musical evidence cannot fit an Artist construction mechanism", source=example["source"])
        weight = _positive_integer(example["posteriorWeight"], "observation.posteriorWeight")
        event_ids = [event["id"] for event in example["events"]]
        if len(set(event_ids)) != len(event_ids):
            fail("conflicting_artist_alignment", "Observed native note identity is duplicated")
        event_map = dict(zip(event_ids, example["events"]))
        motif_map = keyed(example["motifs"])
        latest_motif = {}
        for section in example["sections"]:
            form_state = keyed(result["form"]["states"])[section["function"]]
            grammar_id = form_state["phraseGrammar"]
            phrases = section["phrases"]
            observe_sequence(phrase_counts, grammar_id, phrase_grammars[grammar_id], phrases, weight)
            for phrase in phrases:
                budget.charge(work=1 + len(phrase["harmonies"]) + len(phrase["motifs"]))
                phrase_state = keyed(phrase_grammars[grammar_id]["states"])[phrase["function"]]
                harmonic_id = phrase_state["harmonyGrammar"]
                harmonic_states = keyed(harmony_grammars[harmonic_id]["states"])
                for chord in phrase["harmonies"]:
                    native = harmonic_states.get(chord["function"])
                    if native is None or chord["pitchClasses"] != native["pitchClasses"] or chord["requiredPitchClasses"] != native["requiredPitchClasses"]:
                        fail("unacquired_harmonic_scope", "Different native harmonic content needs an explicitly acquired state", function=chord["function"])
                observe_sequence(harmony_counts, harmonic_id, harmony_grammars[harmonic_id], phrase["harmonies"], weight)
                for motif_id in phrase["motifs"]:
                    motif = motif_map[motif_id]
                    family_id = motif["family"]
                    if family_id not in families or family_id != phrase_state["material"]["family"]:
                        fail("unacquired_motif_scope", "Observed motif belongs to no actual phrase-family scope", motif=motif_id)
                    family = families[family_id]
                    events = [event_map[event_id] for event_id in motif["events"]]
                    if not events or any(event["role"] != family["role"] for event in events):
                        fail("conflicting_motif_alignment", "Motif alignment must retain its actual melodic role")
                    if events != sorted(events, key=lambda event: (event["startTick"], event["id"])):
                        fail("conflicting_motif_alignment", "Motif event correspondence is not in its actual temporal order")
                    counter = motif_counts[family_id]
                    counter["initialDegrees"][events[0]["degree"]] += weight
                    for index, event in enumerate(events):
                        budget.charge(work=1)
                        _positive_integer(event["durationTicks"], "observation.durationTicks")
                        if type(event["degree"]) is not int:
                            fail("unacquired_scale_degree", "Musical interval acquisition needs actual scale-degree evidence")
                        counter["rhythms"][event["durationTicks"]] += weight
                        counter["articulations"][event["articulation"]] += weight
                        counter["velocities"][finite(event["velocity"])] += weight
                        if index:
                            counter["intervals"][event["degree"] - events[index - 1]["degree"]] += weight
                    if motif.get("derivedFrom") is not None:
                        source = motif_map[motif["derivedFrom"]]
                        source_events = [event_map[event_id] for event_id in source["events"]]
                        # The compiled native library keeps one currently
                        # available phrase per material key. Do not fit a
                        # relation into a different family or an introduction.
                        material = phrase_state["material"]
                        budget.charge(work=len(source_events))
                        associate = (source["family"] == family_id and source_events and source["id"] == latest_motif.get(material["key"])
                            and all(event["role"] == family["role"] for event in source_events)
                            and max(event["startTick"] + event["durationTicks"] for event in source_events) <= events[0]["startTick"])
                        relation = infer_native_motif_relation(source_events, events, budget=budget)
                        if relation is not None:
                            counter["relations"].append({"source": example["source"], "from": source["id"], "to": motif["id"],
                                "operators": relation, "posteriorWeight": weight, "uncertainty": deepcopy(motif["uncertainty"])})
                            if associate and material["mode"] != "introduce":
                                bucket = development_counts[(grammar_id, phrase["function"])]
                                identity = json.dumps(relation, sort_keys=True, separators=(",", ":"), allow_nan=False)
                                row = bucket.setdefault(identity, {"operators": relation, "weight": 0, "sourceWorks": set()})
                                row["weight"] += weight
                                row["sourceWorks"].add(example["sourceWork"])
                    latest_motif[phrase_state["material"]["key"]] = motif_id
        for role_id, role in keyed(result["arrangement"]["roles"]).items():
            observations = sorted((event for event in example["events"] if event["role"] == role_id), key=lambda event: (event["startTick"], event["id"]))
            counter = role_counts[role_id]
            for index, event in enumerate(observations):
                budget.charge(work=1)
                if not role["minimum"] <= event["pitch"] <= role["maximum"]:
                    fail("unacquired_playability_scope", "An observed role exceeds its acquired native instrument range", role=role_id)
                counter["pitches"].append((event["pitch"], weight))
                counter["articulations"][event["articulation"]] += weight
                counter["velocities"][finite(event["velocity"])] += weight
                if index:
                    counter["movement"].append((abs(event["pitch"] - observations[index - 1]["pitch"]), weight))
        lineage.append({"source": deepcopy(example["source"]), "sourceWork": example["sourceWork"], "session": example["session"],
            "productionRegime": example["productionRegime"], "posteriorWeight": weight, "uncertainty": deepcopy(example["uncertainty"])})

    def fitted_grammars(grammars, counts):
        for grammar_id, counter in counts.items():
            grammar = grammars[grammar_id]
            states = keyed(grammar["states"])
            grammar["starts"] = [{"value": name, "weight": weight} for name, weight in sorted(counter["start"].items())]
            grammar["ends"] = sorted(counter["ends"])
            for state, durations in counter["durations"].items():
                states[state]["durations"] = [{"value": value, "weight": weight} for value, weight in sorted(durations.items())]
                states[state]["next"] = [{"value": value, "weight": weight} for value, weight in sorted(counter["next"][state].items())]
            grammar["states"] = states
        return grammars

    construction["phraseGrammars"] = fitted_grammars(phrase_grammars, phrase_counts)
    construction["harmonyGrammars"] = fitted_grammars(harmony_grammars, harmony_counts)
    for (grammar_id, phrase_id), observed in sorted(development_counts.items()):
        state = construction["phraseGrammars"][grammar_id]["states"][phrase_id]
        material = state["material"]
        # Observed transformations add actual native operators, not a replay
        # table of observed notes or a vocabulary limited to declared choices.
        # Existing acquired/authorized alternatives remain valid priors.
        operators = {}
        for declared in material["transformations"]:
            key = json.dumps(declared["steps"], sort_keys=True, separators=(",", ":"), allow_nan=False)
            prior = declared.get("fittedSupport", {}).get("priorWeight", declared["weight"])
            if prior:
                row = operators.setdefault(key, {**{k: v for k, v in declared.items() if k != "fittedSupport"}, "weight": 0})
                row["weight"] += prior
        for key, fitted in observed.items():
            row = operators.setdefault(key, {"steps": fitted["operators"], "weight": 0})
            row["fittedSupport"] = {"posteriorWeight": fitted["weight"], "sourceWorks": sorted(fitted["sourceWorks"]),
                "priorWeight": row["weight"], "scope": "exact-native-development-alignment", "independentSelection": "pending"}
            row["weight"] += fitted["weight"]
        material["transformations"] = [operators[key] for key in sorted(operators)]
    for family_id, counter in motif_counts.items():
        for field in ("rhythms", "intervals", "initialDegrees", "articulations", "velocities"):
            if counter[field]:
                families[family_id][field] = [{"value": value, "weight": weight} for value, weight in sorted(counter[field].items())]
        families[family_id]["observedRelations"] = counter["relations"]
    construction["motifFamilies"] = families
    from .knowledge_music_rhythm import fit_rhythmic_responses
    rhythmic=fit_rhythmic_responses(families,[row for row in examples if row["era"]==era_id],
        [row for row in selection if row["era"]==era_id],resolution=result["rhythmTicksPerBeat"],budget=budget)
    for family_id,family in families.items():
        if family_id in rhythmic:
            family["contextualRhythm"]=rhythmic[family_id]
        elif selection:
            family.pop("contextualRhythm",None)
    roles = keyed(result["arrangement"]["roles"])
    for role_id, counter in role_counts.items():
        if counter["pitches"]:
            values = sorted(counter["pitches"])
            total = sum(weight for _, weight in values)
            cumulative = 0
            for value, weight in values:
                cumulative += weight
                if 2 * cumulative >= total:
                    roles[role_id]["preferredPitch"] = value
                    break
            for field in ("articulations", "velocities"):
                roles[role_id][field] = [{"value": value, "weight": weight} for value, weight in sorted(counter[field].items())]
            roles[role_id]["observedMovement"] = [{"interval": value, "posteriorWeight": weight} for value, weight in counter["movement"]]
    from .knowledge_music_orchestration import fit_performance_responses
    heldout = [row for row in selection if row["era"] == era_id]
    fitted = fit_performance_responses(result, [row for row in examples if row["era"] == era_id], heldout, budget=budget)
    for role_id, role in roles.items():
        if role_id in fitted:
            role["performanceResponses"] = fitted[role_id]
        elif heldout:
            # A new held-out split supersedes stale unconfirmed performance
            # dimensions, but it does not delete the authored role and controls.
            role.pop("performanceResponses", None)
    result["arrangement"]["roles"] = roles
    from .knowledge_music_placement import fit_section_placements
    placement = fit_section_placements(result, [row for row in examples if row["era"] == era_id], heldout, budget=budget)
    if placement is not None:
        result["arrangement"]["sectionPlacementLearning"] = placement
    elif heldout and any(section.get("instrumentPlacements") for row in heldout for section in row["sections"]):
        result["arrangement"].pop("sectionPlacementLearning", None)
    construction["acquisitionLineage"] = lineage
    construction["acquisitionState"] = "fitted-native-aligned-factors"
    result["construction"] = construction
    return result


def infer_native_motif_relation(source, target, *, budget):
    """Extract exact relative transposition/inversion/augmentation/fragmentation."""
    if not source or not target or len(target) > len(source):
        return None
    for start in range(len(source) - len(target) + 1):
        segment = source[start:start + len(target)]
        ratio = Fraction(target[0]["durationTicks"], segment[0]["durationTicks"])
        for sign in (1, -1):
            offset = target[0]["degree"] - sign * segment[0]["degree"]
            valid = True
            for before, after in zip(segment, target):
                budget.charge(work=1)
                if after["degree"] != sign * before["degree"] + offset or Fraction(after["durationTicks"], before["durationTicks"]) != ratio or \
                        after["startTick"] - target[0]["startTick"] != ratio * (before["startTick"] - segment[0]["startTick"]):
                    valid = False
                    break
            if valid:
                operators = []
                if start or len(segment) != len(source):
                    operators.append({"kind": "fragment", "indices": list(range(start, start + len(segment)))})
                if sign < 0:
                    # Inversion about zero plus an integer transposition also
                    # expresses a half-degree axis without a fake rounded pivot.
                    operators.append({"kind": "invert", "pivotDegree": 0})
                if offset:
                    operators.append({"kind": "transpose", "degrees": offset})
                if ratio != 1:
                    operators.append({"kind": "augment", "numerator": ratio.numerator, "denominator": ratio.denominator})
                return operators or [{"kind": "retain"}]
    # Same-length returns can articulate an anchor late while keeping the
    # original release. Learn that relation, not four unrelated note values.
    # Closing degrees are revalidated against the actual destination harmony
    # by the existing closure operator before a branch can be selected.
    if len(source) == len(target) and len(source) >= 2:
        changes = {}
        for index, (before, after) in enumerate(zip(source, target)):
            budget.charge(work=4)
            delta = ((after["startTick"] - target[0]["startTick"])
                     - (before["startTick"] - source[0]["startTick"]))
            if (after["durationTicks"] <= 0 or before["durationTicks"] != after["durationTicks"] + delta
                    or delta < 0 or (index + 1 < len(source) and before["degree"] != after["degree"])):
                return None
            if delta:
                changes.setdefault(delta, []).append(index)
        if changes:
            operators = [{"kind": "displace", "indices": indices, "ticks": delta}
                         for delta, indices in sorted(changes.items())]
            if source[-1]["degree"] != target[-1]["degree"]:
                degree = target[-1]["degree"]
                operators.append({"kind": "closure", "indices": [len(source)-1],
                                  "minimumDegree": degree, "maximumDegree": degree})
            return operators
    return None


def acquire_score_fingerprints(examples, policies, *, budget, sample_policies=None):
    """Retain real per-work fingerprints under separately acquired calibration."""
    output = []
    for example in examples:
        if not example.get("source") or not example.get("sourceWork"):
            fail("unavailable_originality_source", "Score fingerprint acquisition requires actual work and source provenance")
        if example.get("kind") == "sample-fingerprint":
            role = example["role"]
            policy = (sample_policies or {}).get(role)
            trace = example.get("fingerprint", {})
            source = example.get("sourceAudioSha256", "")
            if (not isinstance(source, str) or len(source) != 64 or any(symbol not in "0123456789abcdef" for symbol in source)
                    or not policy or not policy.get("calibration") or trace.get("schema") != "asterion.native-sample-fingerprint/1"):
                fail("unavailable_originality_source", "Native sample comparison needs an observed original digest, source trace and calibration", role=role)
            count = _positive_integer(policy["minimumConsecutiveWindows"], "sample.minimumConsecutiveWindows")
            threshold = finite(policy["minimumCorrelation"])
            if count < 2 or not 0 < threshold <= 1:
                fail("unacquired_originality_calibration", "Sample near reuse needs a bounded positive calibrated correlation and consecutive duration", role=role)
            tracks = trace.get("channels")
            if not tracks or not all(isinstance(track, list) and len(track) >= count for track in tracks):
                fail("invalid_originality_fingerprint", "Sample trace must contain each full observed channel and an admissible calibrated extent", role=role)
            budget.charge(work=sum(len(track) for track in tracks))
            identity = sha256(json.dumps({"source": source, "statements": example["evidence"], "role": role, "fingerprint": trace},
                sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()).hexdigest()
            output.append({**deepcopy(policy), "id": identity, "kind": "sample-fingerprint", "source": source,
                "sourceEvidence": deepcopy(example["source"]), "sourceWork": example["sourceWork"],
                "fingerprint": deepcopy(trace), "role": role, "era": example["era"],
                "uncertainty": deepcopy(example["uncertainty"])})
            continue
        roles = sorted({event["role"] for event in example["events"]})
        for role in roles:
            if role not in policies:
                fail("unacquired_originality_calibration", "Actual source role lacks its calibrated similarity scope", role=role)
            policy = deepcopy(policies[role])
            if not policy.get("calibration"):
                fail("unacquired_originality_calibration", "Score similarity cannot invent a historical or empirical threshold", role=role)
            events = sorted((event for event in example["events"] if event["role"] == role), key=lambda event: (event["startTick"], event["id"]))
            budget.charge(work=len(events))
            sequence = [{"pitch": event["pitch"], "startTick": event["startTick"], "durationTicks": event["durationTicks"], "sourceEvent": event["id"]} for event in events]
            identity = sha256(json.dumps({"source": example["source"], "role": role, "events": sequence},
                sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()
            output.append({**policy, "id": identity, "kind": "score", "source": deepcopy(example["source"]), "sourceWork": example["sourceWork"],
                "era": example["era"], "role": role, "events": sequence, "ticksPerBeat": example["ticksPerBeat"],
                "uncertainty": deepcopy(example["uncertainty"])})
    return output


def compile_artist_articulate(artist, profile_id):
    """Render actual Artist-owned articulated modal/harmonic source signals.

    Parameters must be acquired instrument models. This analytic source route
    coexists with acquired learned acoustic closures. It never substitutes a
    generic oscillator for an absent artistic instrument model. Exact absolute
    frame windows permit deterministic subsequent streaming without phase or
    envelope resets at a chunk boundary.
    """
    functions = musical_math()
    knot_value = L([("left", At(V("knots"), V("segment"))), ("right", At(V("knots"), Z("add", V("segment"), C(1)))),
        ("fraction", A("div", A("sub", V("time"), G(V("left"), "/time")), A("sub", G(V("right"), "/time"), G(V("left"), "/time"))))],
        A("add", A("mul", A("sub", C(1.0), V("fraction")), G(V("left"), "/gain")), A("mul", V("fraction"), G(V("right"), "/gain"))))
    curve = T(Q("lt", V("time"), G(At(V("knots"), C(0)), "/time")), C(0.0),
        T(Q("ge", V("time"), G(At(V("knots"), Z("sub", Len(V("knots")), C(1))), "/time")),
            T(Q("eq", V("after"), C("hold")), G(At(V("knots"), Z("sub", Len(V("knots")), C(1))), "/gain"), C(0.0)),
            Fold(Range(C(0), Z("sub", Len(V("knots")), C(1))), C(0.0),
                T(Both(Q("ge", V("time"), G(At(V("knots"), V("segment")), "/time")),
                    Q("lt", V("time"), G(At(V("knots"), Z("add", V("segment"), C(1))), "/time"))), knot_value, V("acc")), "segment")))
    functions["artist.source-curve"] = {"parameters": ["knots", "time", "after"], "body": curve}
    from .knowledge_music_placement import compile_placements, event_placement
    entry = Require(C(False), C(None), "unknown-Artist-acoustic-era")
    for era_id, era in reversed(sorted(keyed(artist["eras"]).items())):
        source_instruments = deepcopy(era["arrangement"]["instruments"])
        instruments = keyed(era["arrangement"]["instruments"])
        roles, slots = keyed(era["arrangement"]["roles"]), keyed(era["arrangement"]["slots"])
        for instrument_id, instrument in instruments.items():
            if not instrument.get("articulationModels"):
                fail("unacquired_artist_instrument", "An instrument label is not an owned acoustic realization model", instrument=instrument_id)
            models = keyed(instrument["articulationModels"])
            if not set(instrument["articulations"]) <= set(models):
                fail("unacquired_artist_instrument", "Every declared articulation needs actual owned source competence", instrument=instrument_id)
            for label, model in models.items():
                if model["kind"] not in ("harmonic", "modal") or model["frequencyPolicy"] not in ("note-ratio", "absolute-hz"):
                    fail("incompatible_artist_source", "This native analytic source needs its actual supported frequency domain", articulation=label)
                if not model.get("evidence") or "uncertainty" not in model or not model["partials"] or len(model["channels"]) not in (1, 2):
                    fail("unacquired_artist_instrument", "Artist source lacks acquired partials, channel layout or evidence", articulation=label)
                if model["phasePolicy"] not in ("fixed", "seeded-uniform"):
                    fail("invalid_artist_source", "Source phase behavior must be explicitly owned")
                for partial in model["partials"]:
                    if finite(partial["frequency"]) <= 0 or finite(partial["decayPerSecond"]) < 0 or finite(partial["risePerSecond"]) < 0:
                        fail("invalid_artist_source", "Modal frequency and decay/rise rates must be physically scoped")
                    finite(partial["amplitude"]); finite(partial["phaseRadians"])
                if finite(model["tailSeconds"]) < 0:
                    fail("invalid_artist_source", "An owned articulation cannot have a negative tail")
                for channel in model["channels"]:
                    finite(channel["gain"])
                    if finite(channel["delaySeconds"]) < 0:
                        fail("invalid_artist_source", "Source channel propagation cannot precede excitation")
                envelope = model["envelope"]
                if envelope["domain"] not in ("note-normalized", "seconds") or envelope["after"] not in ("zero", "hold"):
                    fail("invalid_artist_source", "Articulation envelope requires its actual time and boundary convention")
                for field, knots in (("envelope", envelope["knots"]), ("velocityCurve", model["velocityCurve"])):
                    if len(knots) < 2 or any(finite(knot["time"]) < 0 or finite(knot["gain"]) < 0 for knot in knots) or any(b["time"] <= a["time"] for a, b in zip(knots, knots[1:])):
                        fail("invalid_artist_source", "Owned articulation curves need ordered actual finite knots", field=field)
                if model["velocityCurve"][0]["time"] != 0 or model["velocityCurve"][-1]["time"] != 1:
                    fail("invalid_artist_source", "Velocity realization must cover its complete native unit interval")
            instrument["articulationModels"] = models
            counts = {len(model["channels"]) for model in models.values()}
            if len(counts) != 1:
                fail("incompatible_artist_channels", "Analytic instrument articulations require a declared common native channel layout", instrument=instrument_id)
            instrument["renderChannelCount"] = counts.pop()
        tuning = era["pitch"]["tuning"]
        # E05's performance retains the original Artist wrapper. The source
        # role is selected from its real normalized source record, never from
        # an inferred natural-language instrument description.
        source_id = I("/performance/source/id")
        voice = L([("voices", Filter(I("/performance/score/score/arrangement/voices"), Q("eq", G(V("item"), "/role"), source_id)))],
            Require(Q("eq", Len(V("voices")), C(1)), At(V("voices"), C(0)), "unambiguous-owned-instrument-role"))
        seconds = lambda value: {"op": "rational", "value": value, "float": True}
        placed = compile_placements(era, functions, "artist.source." + era_id)
        placement_bindings = []
        if placed:
            scope = era["arrangement"]["sectionPlacementLearning"]
            placement_bindings = [
                ("placementResolution", I("/performance/score/score/ticksPerBeat")),
                ("placementScope", Require(Both(Q("gt", V("placementResolution"), C(0)),
                    Q("eq", G(At(G(V("artist"), "/eras"), C(era_id)), "/arrangement/sectionPlacementLearning"), C(scope))),
                    C(True), "exact-current-Artist-section-placement-law-and-tick-unit")),
                ("sectionPlacements", Call("artist.source." + era_id + ".form-instrument-assignments", I("/performance/score/score/sections"))),
                ("bindingChecked", Require(Q("eq", V("sectionPlacements"), I("/performance/score/score/arrangement/sectionPlacements")),
                    C(True), "actual-form-section-placements-must-match-the-owned-solver")),
            ]
            route = L([("placementEvent", G(V("event"), "/nativeArtistEvent")),
                       ("route", event_placement(era, V("sectionPlacements")))],
                      Require(Q("eq", V("route"), G(V("placementEvent"), "/instrumentPlacement")),
                          G(V("route"), "/instrument"), "Artist-native-note-must-use-its-actual-assigned-section-instrument"))
        else:
            route = G(V("voice"), "/instrument")
        event_model = At(G(At(C(instruments), V("eventInstrument")), "/articulationModels"), G(V("event"), "/nativeArtistEvent/articulation"))
        events = Map(Filter(I("/performance/realization/events"), Q("eq", G(V("item"), "/source"), source_id)), L([
            ("eventInstrument", route), ("model", event_model), ("start", seconds(G(V("event"), "/start"))), ("duration", seconds(G(V("event"), "/duration"))),
            ("originalFrequency", A("mul", C(tuning["referenceFrequencyHz"]), A("pow", C(2.0), A("div", A("sub", G(V("event"), "/nativeArtistEvent/pitch"), C(tuning["referencePitch"])), C(tuning["semitonesPerOctave"]))))),
            # A clipped E05 solver may select the support, never retune the
            # original. Consume its actual decision rather than silently
            # replacing the selected frequency with a second calculation.
            ("frequency", T(Q("eq", G(V("event"), "/voicedPitch", C(None)), C(None)), V("originalFrequency"),
                Require(Both(Q("eq", G(V("event"), "/voicedPitch"), G(V("event"), "/nativeArtistEvent/pitch")),
                             Q("eq", G(V("model"), "/frequencyPolicy"), C("note-ratio")),
                             Q("gt", G(V("event"), "/frequency_hz"), C(0)),
                             Q("le", A("abs", A("sub", G(V("event"), "/frequency_hz"), V("originalFrequency"))),
                               A("mul", V("originalFrequency"), C(1e-12)))),
                        G(V("event"), "/frequency_hz"), "Artist-support-tuning-must-agree-with-E05-selection"))),
            ("gain", Call("artist.source-curve", G(V("model"), "/velocityCurve"), G(V("event"), "/nativeArtistEvent/velocity"), C("hold")))],
            R(event=V("event"), model=V("model"), start=V("start"), duration=V("duration"), frequency=V("frequency"), gain=V("gain"),
                instrument=V("eventInstrument"))), "event")
        channel = At(G(V("note"), "/model/channels"), V("channelIndex"))
        partial_signal = L([("frequency", T(Q("eq", G(V("note"), "/model/frequencyPolicy"), C("note-ratio")),
            A("mul", G(V("partial"), "/frequency"), G(V("note"), "/frequency")), G(V("partial"), "/frequency"))),
            ("phase", A("add", G(V("partial"), "/phaseRadians"), T(Q("eq", G(V("note"), "/model/phasePolicy"), C("seeded-uniform")),
                A("mul", C(math.tau), A("div", Call("drawIndex", C(2**53), R(seed=I("/performance/seed"), event=G(V("note"), "/event/id"), partial=V("partialIndex")), C(0)), C(float(2**53)))), C(0.0))))],
            Require(Q("lt", V("frequency"), A("div", I("/performance/sampleRate"), C(2.0))), A("mul", G(V("partial"), "/amplitude"),
                A("exp", A("neg", A("mul", G(V("partial"), "/decayPerSecond"), V("time")))),
                T(Q("eq", G(V("partial"), "/risePerSecond"), C(0.0)), C(1.0), A("sub", C(1.0), A("exp", A("neg", A("mul", G(V("partial"), "/risePerSecond"), V("time")))))),
                A("sin", A("add", A("mul", C(math.tau), V("frequency"), V("time")), V("phase")))), "Artist-partial-exceeds-actual-sampled-bandwidth"))
        note_signal = L([("channel", channel), ("time", A("sub", A("sub", A("div", V("frame"), I("/performance/sampleRate")), G(V("note"), "/start")), G(V("channel"), "/delaySeconds")))],
            T(Both(Q("ge", V("time"), C(0.0)), Q("lt", V("time"), A("add", G(V("note"), "/duration"), G(V("note"), "/model/tailSeconds")))),
                A("mul", G(V("note"), "/gain"), G(V("channel"), "/gain"), Call("artist.source-curve", G(V("note"), "/model/envelope/knots"),
                    T(Q("eq", G(V("note"), "/model/envelope/domain"), C("note-normalized")), A("div", V("time"), G(V("note"), "/duration")), V("time")),
                    G(V("note"), "/model/envelope/after")), G({"op": "numeric.sum", "values": Map(Range(C(0), Len(G(V("note"), "/model/partials"))),
                        L([("partial", At(G(V("note"), "/model/partials"), V("partialIndex")))], partial_signal), "partialIndex")}, "/value")), C(0.0)))
        values = Fold(Range(C(0), V("channels")), C([]), Concat(V("acc"), Map(Range(V("startFrame"), Z("add", V("startFrame"), V("frameCount"))),
            G({"op": "numeric.sum", "values": Map(V("notes"), note_signal, "note")}, "/value"), "frame")), "channelIndex")
        note_domain = Both(Q("gt", G(V("note"), "/duration"), C(0.0)),
            Q("eq", Len(G(V("note"), "/model/channels")), V("channels")),
            Q("ge", G(V("note"), "/event/nativeArtistEvent/pitch"), G(V("role"), "/minimum")),
            Q("le", G(V("note"), "/event/nativeArtistEvent/pitch"), G(V("role"), "/maximum")),
            Q("ge", G(V("note"), "/event/nativeArtistEvent/velocity"), C(0.0)),
            Q("le", G(V("note"), "/event/nativeArtistEvent/velocity"), C(1.0)),
            Q("le", A("mul", A("add", G(V("note"), "/start"), G(V("note"), "/duration"), G(V("note"), "/model/tailSeconds"),
                Fold(G(V("note"), "/model/channels"), C(0.0), A("max", V("acc"), G(V("item"), "/delaySeconds")))), I("/performance/sampleRate")), I("/performance/sampleCount")))
        extent_ok = Q("eq", Len(Filter(V("notes"), note_domain, "note")), Len(V("notes")))
        body = L([("artist", owned_profile_domain(profile_id, "artist")), ("voice", voice), ("instrument", At(C(instruments), G(V("voice"), "/instrument"))),
            ("role", At(C(roles), source_id)), ("slot", At(C(slots), G(V("voice"), "/slot"))),
            *placement_bindings,
            ("notes", events), ("startFrame", G(I("/performance"), "/window/startFrame", C(0))),
            ("frameCount", G(I("/performance"), "/window/frameCount", I("/performance/sampleCount")))],
            Require(Both(Q("eq", G(At(G(V("artist"), "/eras"), C(era_id)), "/arrangement/instruments"), C(source_instruments)),
                Q("in", G(V("voice"), "/slot"), G(V("role"), "/slots")), Q("eq", G(V("slot"), "/instrument"), G(V("voice"), "/instrument")),
                Q("gt", I("/performance/sampleRate"), C(0)), Q("gt", I("/performance/sampleCount"), C(0)), Q("ge", V("startFrame"), C(0)), Q("gt", V("frameCount"), C(0)),
                Q("le", Z("add", V("startFrame"), V("frameCount")), I("/performance/sampleCount"))),
                L([("channels", G(V("instrument"), "/renderChannelCount"))], Require(extent_ok,
                    R(waveform=R(signal=R(shape=List(C(1), V("channels"), V("frameCount")), values=values, dtype=C("float64")), sampleRate=I("/performance/sampleRate"),
                        clock=R(sampleRate=I("/performance/sampleRate"), sampleCount=V("frameCount"), startFrame=V("startFrame"), totalSampleCount=I("/performance/sampleCount")),
                        source=R(artist=G(V("artist"), "/identity"), era=C(era_id), role=source_id,
                            **({"instruments": {"op": "unique", "value": Map(V("notes"), G(V("item"), "/instrument"))}}
                               if placed else {"instrument": G(V("voice"), "/instrument")})),
                         construction=Map(V("notes"), Merge(R(event=G(V("item"), "/event/id"), sourceModel=G(V("item"), "/model"),
                             **({"instrument": G(V("item"), "/instrument")} if placed else {})),
                             T(Q("eq", G(V("item"), "/event/voicedPitch", C(None)), C(None)), C({}),
                               R(voicedPitch=G(V("item"), "/event/voicedPitch"), performedFrequencyHz=G(V("item"), "/frequency"))))),
                        uncertainty=Map(V("notes"), G(V("item"), "/model/uncertainty")),
                        activity=T(Q("eq", Len(V("notes")), C(0)), C("declared-inactive-role"), C("articulated-source")), canonicalMutation=C(False))),
                    "Artist-signal-window-would-truncate-source-tail-or-channel-layout")), "owned-Artist-acoustic-source-and-exact-clock"))
        entry = T(Q("eq", I("/performance/score/score/era"), C(era_id)), body, entry)
    return Program(entry, functions)


def compile_artist_source_extent(artist, profile_id):
    """Retain an exact owned upper bound on articulation and channel tails."""
    entry = Require(C(False), C(None), "unknown-Artist-source-extent-era")
    for era_id, era in reversed(sorted(keyed(artist["eras"]).items())):
        observations = []
        maximum = Fraction(0)
        source_instruments = era["arrangement"]["instruments"]
        for instrument_id, instrument in keyed(source_instruments).items():
            if instrument.get("articulationModels"):
                for articulation, model in keyed(instrument["articulationModels"]).items():
                    tail = Fraction(finite(model["tailSeconds"]))
                    if tail < 0 or not model["channels"]:
                        fail("invalid_artist_tail", "Actual source tail and channel propagation must be explicit")
                    delay = max(Fraction(finite(channel["delaySeconds"])) for channel in model["channels"])
                    if delay < 0:
                        fail("invalid_artist_tail", "Channel propagation cannot precede source excitation")
                    extent = tail + delay
                    observations.append({"instrument": instrument_id, "articulation": articulation,
                        "tail": list(tail.as_integer_ratio()), "channelDelay": list(delay.as_integer_ratio()), "evidence": deepcopy(model["evidence"])})
                    maximum = max(maximum, extent)
            else:
                boundary = instrument.get("sourceBoundary")
                if not boundary or boundary.get("operation") != "artist.articulate" or not boundary.get("evidence"):
                    fail("unacquired_artist_tail", "A learned source requires its actual owned terminal-support contract", instrument=instrument_id)
                declared = boundary["renderTailSeconds"]
                extent = Fraction(declared["numerator"], declared["denominator"]) if isinstance(declared, dict) else Fraction(finite(declared))
                if extent < 0:
                    fail("invalid_artist_tail", "An owned learned source tail cannot be negative")
                maximum = max(maximum, extent)
                observations.append({"instrument": instrument_id, "sourceBoundary": deepcopy(boundary)})
        if maximum.numerator > 2**63 - 1 or maximum.denominator > 2**64 - 1:
            fail("numeric_scope_unavailable", "Exact Artist tail is outside the declared portable rational domain")
        body = L([("artist", owned_profile_domain(profile_id, "artist"))], Require(
            Q("eq", G(At(G(V("artist"), "/eras"), C(era_id)), "/arrangement/instruments"), C(source_instruments)),
            R(renderTailSeconds=C({"numerator": maximum.numerator, "denominator": maximum.denominator}),
              evidence=C(observations), scope=C("owned-era-source-support-upper-bound")), "current-owned-Artist-source-support"))
        entry = T(Q("eq", I("/era"), C(era_id)), body, entry)
    return Program(entry)


def fit_native_articulations(observations, era_id, era, policy, *, budget):
    """Acquire articulated partial parameters by bounded variable projection.

    Isolated permitted observations retain real clocks, channels, phonation
    uncertainty and provenance. Linear amplitudes/phases are solved jointly;
    the declared native frequency/decay/rise variables are fitted through a
    bounded projected Gauss--Newton search. No source waveform is replaced by
    an invented spectrum, and no fit is called independently validated.
    """
    import numpy as np
    result = deepcopy(era)
    instruments = keyed(result["arrangement"]["instruments"])
    groups = defaultdict(list)
    for observation in observations:
        if observation["era"] != era_id:
            continue
        if observation.get("status") != "observed" or not observation.get("evidence"):
            fail("unavailable_instrument_evidence", "Acoustic fitting requires an actual isolated, supported observation")
        if observation.get("partition") in ("validation", "test", "holdout"):
            fail("evidence_partition_violation", "Held-out acoustic signals cannot fit Artist source parameters")
        groups[(observation["instrument"], observation["articulation"])].append(observation)
    iterations = _positive_integer(policy["maximumIterations"], "acoustic.maximumIterations")
    damping, residual_tolerance = finite(policy["damping"]), finite(policy["residualTolerance"])
    line_steps = policy["lineSearch"]
    if damping <= 0 or residual_tolerance <= 0 or not line_steps or any(not 0 < finite(value) <= 1 for value in line_steps):
        fail("invalid_acquisition_policy", "Acoustic source fitting requires its explicit numerical trust policy")
    if not 0 < finite(policy["rankTolerance"]) < 1:
        fail("invalid_acquisition_policy", "Acoustic source rank tolerance must retain its actual numerical policy")

    def curve(knots, times, after):
        return np.interp(times, np.asarray([point["time"] for point in knots]), np.asarray([point["gain"] for point in knots]),
                         left=0.0, right=knots[-1]["gain"] if after == "hold" else 0.0)

    for (instrument_id, label), rows in groups.items():
        if instrument_id not in instruments or label not in keyed(instruments[instrument_id]["articulationModels"]):
            fail("unacquired_instrument_scope", "Observed articulation needs an actual independently scoped source topology", instrument=instrument_id, articulation=label)
        models = keyed(instruments[instrument_id]["articulationModels"])
        model = models[label]
        if model["phasePolicy"] not in ("fixed", "seeded-uniform"):
            fail("invalid_acquisition_policy", "Acoustic source phase must be fixed or independently varied under its declared distribution")
        variables = model["fitVariables"]
        partials = model["partials"]
        if not partials:
            fail("unacquired_instrument_topology", "Acoustic fit cannot invent an absent native source topology")
        for variable in variables:
            if variable["field"] not in ("frequency", "decayPerSecond", "risePerSecond") or type(variable["partial"]) is not int or not 0 <= variable["partial"] < len(partials):
                fail("invalid_acquisition_policy", "Acoustic fit variable names no actual native model parameter")
            if finite(variable["minimum"]) > finite(variable["maximum"]) or finite(variable["step"]) <= 0 or finite(variable["tolerance"]) <= 0:
                fail("invalid_acquisition_policy", "Acoustic fit parameter has no finite explicit bounds or numerical scale")
        if len({(row["partial"], row["field"]) for row in variables}) != len(variables):
            fail("invalid_acquisition_policy", "Acoustic fit parameter identity is duplicated")
        sample_count = sum(math.prod(row["signal"]["shape"]) for row in rows)
        # Input, design, finite-difference residuals, factors and candidate
        # matrices coexist. Charge before allocating their actual arrays.
        allocation = sample_count * 8 * (8 + 4 * len(partials) + 2 * len(variables))
        allocation += 8 * (len(variables) ** 2 + 8 * len(partials) ** 2)
        budget.charge(work=sample_count, reserve=allocation)
        try:
            actual_rows = []
            for row in rows:
                signal = row["signal"]
                shape = signal["shape"]
                if signal["layout"] != "TC" or signal["dtype"] not in ("float32", "float64") or len(shape) != 2 or shape[1] != len(model["channels"]) or len(signal["values"]) != math.prod(shape):
                    fail("incompatible_acoustic_observation", "An isolated source must preserve its actual frame/channel layout")
                rate, onset, gate = row["sampleRate"], row["onsetSample"], row["gateSamples"]
                _positive_integer(rate, "observation.sampleRate"); _positive_integer(gate, "observation.gateSamples")
                if type(onset) is not int or onset < 0 or onset + gate > shape[0] or finite(row["frequencyHz"]) <= 0 or not 0 <= finite(row["velocity"]) <= 1 or finite(row["sigma"]) <= 0:
                    fail("incompatible_acoustic_observation", "An isolated source lacks exact onset, gate, frequency or measurement uncertainty")
                samples = np.asarray(signal["values"], dtype=np.float64).reshape(shape)
                if not np.isfinite(samples).all():
                    fail("invalid_acoustic_observation", "The observed audio contains nonfinite source samples")
                times = (np.arange(shape[0], dtype=np.float64) - onset) / rate
                actual_rows.append((row, samples, times, gate / rate))
            theta = np.asarray([finite(partials[variable["partial"]][variable["field"]]) for variable in variables], dtype=np.float64)
            lower = np.asarray([variable["minimum"] for variable in variables], dtype=np.float64)
            upper = np.asarray([variable["maximum"] for variable in variables], dtype=np.float64)
            if np.any(theta < lower) or np.any(theta > upper):
                fail("invalid_acquisition_initialization", "Declared source fitting initialization lies outside its actual parameter bounds")

            def project(parameters):
                native_partials = deepcopy(partials)
                for variable, value in zip(variables, parameters):
                    native_partials[variable["partial"]][variable["field"]] = float(value)
                designs, targets, observation_extents = [], [], []
                for observation, samples, times, duration in actual_rows:
                    observation_extents.append(samples.size)
                    velocity = float(curve(model["velocityCurve"], np.asarray([observation["velocity"]]), "hold")[0])
                    for channel_index, channel in enumerate(model["channels"]):
                        local = times - channel["delaySeconds"]
                        inside = (local >= 0) & (local < duration + model["tailSeconds"])
                        relative = local / duration if model["envelope"]["domain"] == "note-normalized" else local
                        envelope = curve(model["envelope"]["knots"], relative, model["envelope"]["after"]) * inside
                        columns = []
                        for partial in native_partials:
                            frequency = partial["frequency"] * observation["frequencyHz"] if model["frequencyPolicy"] == "note-ratio" else partial["frequency"]
                            if not 0 < frequency < observation["sampleRate"] / 2 or partial["decayPerSecond"] < 0 or partial["risePerSecond"] < 0:
                                fail("invalid_acoustic_parameter", "Candidate source parameters exceed their actual sampling or physical domain")
                            positive_time = np.maximum(local, 0)
                            decay = np.exp(-partial["decayPerSecond"] * positive_time)
                            rise = 1.0 if partial["risePerSecond"] == 0 else -np.expm1(-partial["risePerSecond"] * positive_time)
                            amplitude = envelope * decay * rise * velocity * channel["gain"] / observation["sigma"]
                            phase = math.tau * frequency * local
                            columns.extend((amplitude * np.sin(phase), amplitude * np.cos(phase)))
                        designs.append(np.stack(columns, axis=1))
                        targets.append(samples[:, channel_index] / observation["sigma"])
                design, target = np.concatenate(designs, axis=0), np.concatenate(targets)
                budget.charge(work=design.shape[0] * design.shape[1] ** 2)
                if model["phasePolicy"] == "fixed":
                    coefficients, _, rank, singular = np.linalg.lstsq(design, target, rcond=policy["rankTolerance"])
                    if rank != design.shape[1] or not np.isfinite(coefficients).all():
                        fail("underdetermined_acoustic_source", "Actual source observations do not identify every retained modal coefficient")
                    residual = design @ coefficients - target
                else:
                    coefficients, residuals, singular_values = [], [], []
                    start = 0
                    for extent in observation_extents:
                        observed_design, observed_target = design[start:start + extent], target[start:start + extent]
                        current, _, rank, singular = np.linalg.lstsq(observed_design, observed_target, rcond=policy["rankTolerance"])
                        if rank != observed_design.shape[1] or not np.isfinite(current).all():
                            fail("underdetermined_acoustic_source", "An independently phased observation does not identify its actual modal coefficients")
                        coefficients.append(current); residuals.append(observed_design @ current - observed_target); singular_values.append(singular)
                        start += extent
                    coefficients, residual, singular = np.stack(coefficients), np.concatenate(residuals), np.concatenate(singular_values)
                return float(residual @ residual), residual, coefficients, singular

            loss, residual, coefficients, singular = project(theta)
            trace, converged = [], False
            for iteration in range(iterations):
                if not variables:
                    converged = True
                    break
                jacobian = []
                for index, variable in enumerate(variables):
                    plus, minus = theta.copy(), theta.copy()
                    plus[index] = min(upper[index], theta[index] + variable["step"])
                    minus[index] = max(lower[index], theta[index] - variable["step"])
                    if plus[index] == minus[index]:
                        jacobian.append(np.zeros_like(residual))
                    else:
                        jacobian.append((project(plus)[1] - project(minus)[1]) / (plus[index] - minus[index]))
                matrix = np.stack(jacobian, axis=1)
                normal = matrix.T @ matrix + damping * np.eye(len(variables))
                delta = np.linalg.solve(normal, -(matrix.T @ residual))
                accepted = None
                for fraction in line_steps:
                    candidate = np.minimum(upper, np.maximum(lower, theta + fraction * delta))
                    proposed = project(candidate)
                    if proposed[0] < loss:
                        accepted = (candidate, proposed)
                        break
                if accepted is None:
                    projected = np.minimum(upper, np.maximum(lower, theta + delta)) - theta
                    converged = bool(np.all(np.abs(projected) <= np.asarray([variable["tolerance"] for variable in variables])))
                    trace.append({"iteration": iteration, "loss": loss, "accepted": False, "converged": converged})
                    break
                candidate, proposed = accepted
                previous_loss = loss
                normalized_change = np.abs(candidate - theta) / np.asarray([variable["tolerance"] for variable in variables])
                theta, (loss, residual, coefficients, singular) = candidate, proposed
                converged = bool(np.max(normalized_change) <= 1 and abs(previous_loss - loss) <= residual_tolerance * max(1.0, previous_loss))
                trace.append({"iteration": iteration, "loss": loss, "accepted": True, "converged": converged})
                if converged:
                    break
            if not converged:
                fail("unresolved_acoustic_fit", "Bounded source acquisition has not converged; it is not operational acquired content", instrument=instrument_id, articulation=label, trace=trace)
            for variable, value in zip(variables, theta):
                partials[variable["partial"]][variable["field"]] = float(value)
            for index, partial in enumerate(partials):
                if model["phasePolicy"] == "fixed":
                    sine, cosine = coefficients[2 * index:2 * index + 2]
                    partial["amplitude"] = float(math.hypot(sine, cosine))
                    partial["phaseRadians"] = float(math.atan2(cosine, sine))
                else:
                    amplitudes = np.hypot(coefficients[:, 2 * index], coefficients[:, 2 * index + 1])
                    weights = np.asarray([1.0 / row["sigma"] ** 2 for row in rows])
                    if not np.isfinite(weights).all() or not np.isfinite(amplitudes).all() or weights.sum() <= 0:
                        fail("invalid_acoustic_uncertainty", "Actual independent-phase measurement weights are outside the numeric domain")
                    partial["amplitude"] = float(np.average(amplitudes, weights=weights))
                    # The declared phase origin remains a gauge for the owned
                    # uniform generator; measured phases remain actual evidence.
                    partial["phaseObservations"] = [{"amplitude": float(amplitude), "phaseRadians": float(math.atan2(coefficients[row, 2 * index + 1], coefficients[row, 2 * index])),
                        "evidence": deepcopy(rows[row]["evidence"])} for row, amplitude in enumerate(amplitudes)]
            model["partials"] = partials
            model["evidence"] = [deepcopy(row["evidence"]) for row in rows]
            model["fit"] = {"weightedResidualEnergy": loss, "observedScalars": sample_count, "singularValues": singular.tolist(),
                "trace": trace, "acquisitionState": "fitted-variable-projection", "independentAcousticValidation": "required"}
            model["uncertainty"] = {"observations": [deepcopy(row["uncertainty"]) for row in rows], "fit": deepcopy(model["fit"])}
            models[label] = model
            instruments[instrument_id]["articulationModels"] = models
        finally:
            budget.release(allocation)
    result["arrangement"]["instruments"] = instruments
    return result

