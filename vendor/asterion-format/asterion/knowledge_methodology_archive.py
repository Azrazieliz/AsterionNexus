"""File-owned MAP-Elites reproduction and whole-population selection.

The archive contains actual native constructions and their intervention and
constraint receipts. Its descriptors, quality law, interfaces and variation
ranges belong to the particular Methodology. Neither a descriptor nor a high
quality score can admit an invalid construction. The same bounded algorithms
are embedded in ordinary production and the authenticated Laboratory task.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj,
    fail, finite, keyed, random_functions, compile_dpo, owned_profile_domain,
)
from .knowledge_methodology import matching_functions


FAMILIES = {"role-topology", "function-distribution", "silhouette", "expression"}


def validate_archive_policy(methodology):
    """Require actual acquired laws; never manufacture artistic binning."""
    policy = methodology.get("archiveSearch")
    if not isinstance(policy, dict) or policy.get("schema") != "asterion.methodology-map-elites/1":
        fail("unacquired_methodology_archive", "Methodology requires its actual MAP-Elites descriptors and reproduction laws")
    if not policy.get("authority") or not policy.get("scope") or not policy.get("evidence"):
        fail("unscoped_methodology_archive", "Archive measurements and variation require their own authority, scope and evidence")
    axes = keyed(policy.get("axes", {}))
    if not axes or any(not isinstance(axis.get("family"), str) or not axis["family"].strip() for axis in axes.values()):
        fail("incomplete_methodology_archive", "Archive axes must measure actual declared domain families")
    if methodology.get("selectionPolicy", {}).get("phaseOnePopulation") == 15 and not FAMILIES <= {axis["family"] for axis in axes.values()}:
        fail("incomplete_methodology_archive", "Historical phase-one studies retain their declared character-diversity families")
    for name, axis in axes.items():
        if axis.get("path"):
            if not isinstance(axis["path"], str) or not axis["path"].startswith("/"):
                fail("invalid_archive_measurement", "An archive measurement must select actual native state", axis=name)
        elif not isinstance(axis.get("expression"), dict) or not axis["expression"].get("op") or axis["expression"]["op"] == "const":
            fail("unacquired_archive_measurement", "An archive axis needs an operative native measurement", axis=name)
        kind = axis.get("kind")
        if kind == "interval":
            boundaries = list(map(finite, axis.get("boundaries", ())))
            if len(boundaries) < 2 or any(a >= b for a, b in zip(boundaries, boundaries[1:])):
                fail("invalid_archive_bins", "Numeric archive bins require strictly ordered finite owned boundaries", axis=name)
        elif kind == "categorical":
            values = axis.get("values")
            if not isinstance(values, list) or not values or any(value is None for value in values) or any(value in values[:index] for index, value in enumerate(values)):
                fail("invalid_archive_bins", "Categorical archive bins require distinct actual admitted values", axis=name)
        elif kind != "native-signature":
            fail("invalid_archive_bins", "Archive bins require an actual supported native partition", axis=name)
    quality = policy.get("quality", {})
    if quality.get("direction") not in ("maximize", "minimize") or not isinstance(quality.get("expression"), dict) or quality["expression"].get("op") in (None, "const"):
        fail("unacquired_archive_quality", "Quality ordering needs the Methodology's actual native measurement")
    bounds = policy.get("bounds", {})
    for name in ("maximumCells", "maximumGraphNodes", "maximumRegionNodes", "maximumRegions", "maximumCrossovers",
                 "maximumSelectionStates", "maximumSelectionFrontier", "minimumGenerations"):
        if type(bounds.get(name)) is not int or not 1 <= bounds[name] <= (1 << 64) - 1:
            fail("unbounded_methodology_archive", "Archive search requires finite positive owned bounds", field=name)
    if bounds["maximumRegionNodes"] > bounds["maximumGraphNodes"] or bounds["maximumRegions"] ** 2 > (1 << 64) - 1:
        fail("unbounded_methodology_archive", "Region grants exceed their actual graph or exact search representation")
    crossover = policy.get("crossover", {})
    if not isinstance(crossover.get("graphPath"), str) or not crossover["graphPath"].startswith("/"):
        fail("unacquired_native_crossover", "Crossover must select the actual owned attributed hypergraph")
    for name in ("compatible", "cost"):
        expression = crossover.get(name)
        if not isinstance(expression, dict) or not expression.get("op") or (name == "compatible" and expression["op"] == "const"):
            fail("unacquired_native_crossover", "Boundary correspondence needs actual typed compatibility and costs", field=name)
    mutations = policy.get("mutations", {})
    rules = keyed(methodology["rules"])
    if not mutations.get("rules") or any(name not in rules or "left" not in rules[name] or "right" not in rules[name] for name in mutations["rules"]):
        fail("unacquired_native_mutations", "Rule mutations must name actual owned DPO productions")
    parameters = mutations.get("parameters", ())
    if not parameters:
        fail("unacquired_native_mutations", "Parameter variation needs actual owned native parameter intervals")
    occupied = set()
    for parameter in parameters:
        if not isinstance(parameter.get("path"), str) or not parameter["path"].startswith("/") or not parameter.get("role"):
            fail("unacquired_native_mutations", "A parameter mutation needs its actual native path and domain role")
        lower, upper = finite(parameter["minimum"]), finite(parameter["maximum"])
        if lower >= upper or parameter.get("mode") not in ("resample", "offset"):
            fail("invalid_native_mutation", "Native variation requires an ordered finite interval and declared law")
        if parameter["mode"] == "offset" and finite(parameter.get("maximumStep", 0)) <= 0:
            fail("invalid_native_mutation", "A bounded parameter offset requires its actual positive step")
        alignment = parameter.get("semanticAlignment")
        paths = [parameter["path"]]
        if alignment is not None:
            if not isinstance(alignment, dict) or set(alignment) != {"canonicalScope","tolerance","variants","evidence"}:
                fail("invalid_semantic_alignment", "Semantic parameter correspondence must be explicitly authored and evidence-bound")
            canonical = alignment["canonicalScope"]
            if (not isinstance(canonical, dict) or set(canonical) != {"role","semanticType","semanticAnchor","unit","frame"}
                    or canonical["role"] != parameter["role"] or any(not isinstance(v,str) or not v for v in canonical.values())
                    or finite(alignment["tolerance"]) < 0):
                fail("invalid_semantic_alignment", "Actual canonical role, stable anchor, unit, frame and numerical tolerance required")
            roots = alignment["evidence"]
            if (not isinstance(roots,list) or not roots or any(not isinstance(v,str) or len(v)!=64 or any(c not in "0123456789abcdef" for c in v) for v in roots)
                    or len(set(roots)) != len(roots) or not isinstance(policy["evidence"],list) or not set(roots)<=set(policy["evidence"])):
                fail("invalid_semantic_alignment", "Correspondence requires exact evidence already granted to the owned Methodology")
            variants = alignment["variants"]
            if not isinstance(variants,list) or not 1<=len(variants)<=64:
                fail("invalid_semantic_alignment", "Bounded actual representation alternatives required")
            paths = []
            for variant in variants:
                if not isinstance(variant,dict) or set(variant) not in ({"path","scope","scale","offset"}, {"path","scope","projection","direction","offset"}):
                    fail("invalid_semantic_alignment", "An actual scalar or vector correspondence requires a native path and typed local scope")
                if "projection" in variant:
                    projection, direction = variant["projection"], variant["direction"]
                    if (not isinstance(projection,list) or not isinstance(direction,list)
                            or not 1<=len(projection)<=16 or len(direction)!=len(projection)
                            or abs(sum(finite(a)*finite(z) for a,z in zip(projection,direction))-1.0)>1e-10):
                        fail("invalid_semantic_alignment", "Vector update direction must be dual to the authored projection")
                elif finite(variant["scale"])==0:
                    fail("invalid_semantic_alignment", "Scalar conversion must be nonzero")
                path, local = variant["path"], variant["scope"]
                if (not isinstance(path,str) or not path.startswith("/") or len(path)>4096 or not isinstance(local,dict)
                        or any(local.get(k)!=canonical[k] for k in ("role","semanticType","semanticAnchor"))
                        or not local.get("representation") or not (local.get("unit") or local.get("units"))
                        or not (local.get("frame") or local.get("coordinateFrame"))):
                    fail("invalid_semantic_alignment", "Exact typed local representation and actual affine conversion required")
                finite(variant["offset"]);paths.append(path)
            if parameter["path"] not in paths:
                fail("invalid_semantic_alignment", "The primary authored native parameter must be one actual variant")
        for path in paths:
            if len(occupied)>=4096 or any(path==other or path.startswith(other+"/") or other.startswith(path+"/") for other in occupied):
                fail("overlapping_semantic_alignment", "One actual field cannot be governed by competing parameter laws")
            occupied.add(path)
    return policy


def _inputs(expression, source):
    if isinstance(expression, list):
        return [_inputs(value, source) for value in expression]
    if not isinstance(expression, dict) or expression.get("op") == "const":
        return deepcopy(expression)
    if expression.get("op") == "input":
        return G(source, expression.get("path", ""))
    return {name: _inputs(value, source) for name, value in expression.items()}


def archive_measurement(policy):
    """The same native measurement and calibrated cost in generation and MAP-Elites."""
    numeric = lambda value: G({"op": "match", "value": value, "pattern": {"$var": "value", "$type": "number"}}, "/matched")
    digest = lambda domain, value: {"op": "digest", "domain": "Methodology-archive-" + domain + "/1", "value": value}
    cohort = lambda candidate: digest("frozen-cohort", R(bindings=G(candidate, "/bindings"), controls=G(candidate, "/controls")))
    candidate_digest = lambda candidate: digest("native-design", R(native=G(candidate, "/native"), bindings=G(candidate, "/bindings"), controls=G(candidate, "/controls")))
    # Each observation derives both its cell and quality from the actual native
    # design. Missing/out-of-domain descriptors are retained as unavailable.
    measures = []
    for name, axis in sorted(keyed(policy["axes"]).items()):
        expression = G(V("native"), axis["path"], C(None)) if axis.get("path") else deepcopy(axis["expression"])
        if axis["kind"] == "interval":
            boundaries = list(map(finite, axis["boundaries"]))
            bin_value = T(Both(numeric(V("value")), Q("ge", V("value"), C(boundaries[0])), Q("le", V("value"), C(boundaries[-1]))),
                Fold(C(boundaries[1:-1]), C(0), T(Q("ge", V("value"), V("edge")), Z("add", V("rank"), C(1)), V("rank")), "edge", "rank"), C(None))
        elif axis["kind"] == "categorical":
            bin_value = T(Q("in", V("value"), C(axis["values"])), V("value"), C(None))
        else:
            bin_value = T(Q("ne", V("value"), C(None)), digest("signature/" + name, V("value")), C(None))
        measures.append(List(C(name), L([("value", expression), ("bin", bin_value)],
            R(family=C(axis["family"]), value=V("value"), bin=V("bin"), available=Q("ne", V("bin"), C(None))))))
    measure = L([("native", G(V("candidate"), "/native")), ("measurements", Obj(List(*measures))),
        ("quality", deepcopy(policy["quality"]["expression"]))],
        Require(Both(numeric(V("quality")), Q("eq", Len(Filter(Entries(V("measurements")), G(At(V("item"), C(1)), "/available"))), C(len(measures)))),
            R(cohort=cohort(V("candidate")), measurements=V("measurements"), quality=V("quality"),
                qualityCost=T(C(policy["quality"]["direction"] == "maximize"), A("neg", V("quality")), V("quality")),
                key=digest("cell", R(cohort=cohort(V("candidate")), bins=Obj(Map(Entries(V("measurements")), List(At(V("item"), C(0)), G(At(V("item"), C(1)), "/bin")))))),
                nativeDigest=candidate_digest(V("candidate")), nativeStateDigest=digest("native-state", V("native"))),
            "actual-observed-archive-descriptors-and-quality"))
    return measure


def _written_preferences(candidate):
    rows = G(candidate, "/validation/writtenEvaluation/trace", C([]))
    return Map(Filter(rows, Q("eq", G(V("item"), "/kind"), C("preference"))),
               R(rule=G(V("item"), "/rule"), status=G(V("item"), "/status")))


def _preference_dominance(left, right, *, population=False):
    """Tie-break only comparable evidence, not missed or inapplicable clauses."""
    def rows(value):
        return Map(value, _written_preferences(V("candidate")), "candidate") if population else List(_written_preferences(value))
    comparable = List(C("satisfied"), C("not-satisfied"))
    # Preferences are signed in rule order; the frozen population preserves
    # slot correspondence. Unknown and exempt match only themselves.
    compare_clause = L([
        ("a", At(V("actual"), V("clause"))), ("b", At(V("prior"), V("clause"))),
        ("aStatus", G(V("a"), "/status")), ("bStatus", G(V("b"), "/status"))],
        T(Q("ne", G(V("a"), "/rule"), G(V("b"), "/rule")), C("incomparable"),
          T(Q("eq", V("aStatus"), V("bStatus")), C("equal"),
            T(Both(Q("in", V("aStatus"), comparable), Q("in", V("bStatus"), comparable)),
              T(Q("eq", V("aStatus"), C("satisfied")), C("better"), C("worse")), C("incomparable")))))
    compare_slot = L([
        ("actual", At(V("leftRows"), V("slot"))), ("prior", At(V("rightRows"), V("slot")))],
        T(Q("eq", Len(V("actual")), Len(V("prior"))),
          Map(Range(C(0), Len(V("actual"))), compare_clause, "clause"), List(C("incomparable"))))
    pairs = Map(Range(C(0), Len(V("leftRows"))), compare_slot, "slot")
    wins = L([("comparisons", Fold(pairs, C([]), Concat(V("acc"), V("item"))))],
        Both(Q("in", C("better"), V("comparisons")),
             Q("eq", Q("in", C("worse"), V("comparisons")), C(False)),
             Q("eq", Q("in", C("incomparable"), V("comparisons")), C(False))))
    return L([("leftRows", rows(left)), ("rightRows", rows(right))],
        T(Q("eq", Len(V("leftRows")), Len(V("rightRows"))), wins, C(False)))


def archive_functions(methodology, namespace, invoke, *, profile_id=None):
    """Compile actual native archive/graph algorithms into an owned closure."""
    policy = validate_archive_policy(methodology)
    if namespace is None:
        fail("unbound_archive_namespace", "New internal graph identities require the actual owning file namespace")
    bounds = policy["bounds"]
    functions = random_functions()
    prefix = "methodology.archive."
    call = lambda name, *args: Call(prefix + name, *args)
    define = lambda name, parameters, body: functions.update({prefix + name: {"parameters": parameters, "body": body}})
    neg = lambda value: {"op": "not", "value": value}
    keys = lambda value: {"op": "keys", "value": value}
    unique = lambda value: {"op": "unique", "value": value}
    take = lambda value, count: Filter(value, Q("lt", V("index"), count))
    for name, function in policy.get("functions", {}).items():
        if name in functions or name.startswith(prefix):
            fail("native_function_collision", "Archive laws cannot replace native search or sampling functions", function=name)
        functions[name] = deepcopy(function)

    measure = archive_measurement(policy)
    define("measure", ["candidate", "context"], {"op": "attempt", "value": measure})
    define("initial", [], R(schema=C("asterion.methodology-archive/1"), cells=C([]), attempts=C(0), observations=C(0),
        accepted=C(0), unavailable=C([]), capacityReached=C(False)))
    measured = G(V("observation"), "/value")
    cell = Merge(measured, R(elite=V("candidate"), visits=C(1), allocated=C(1)))
    quality_improves = Q("lt", G(measured, "/qualityCost"), G(V("old"), "/qualityCost"))
    written = "writtenPolicy" in methodology
    if written:
        quality_improves = Either(quality_improves,
            T(Q("eq", G(measured, "/qualityCost"), G(V("old"), "/qualityCost")),
              _preference_dominance(V("candidate"), G(V("old"), "/elite")), C(False)))
    replace_elite = T(quality_improves,
        Merge(measured, R(elite=V("candidate"), visits=Z("add", G(V("old"), "/visits"), C(1)), allocated=G(V("old"), "/allocated"))),
        Merge(V("old"), R(visits=Z("add", G(V("old"), "/visits"), C(1)))))
    valid = Both(Q("ne", G(V("candidate"), "/native", C(None)), C(None)),
        Q("eq", G(V("candidate"), "/validation/valid", C(False)), C(True)),
        Q("eq", G(V("candidate"), "/integrationEvidence/valid", C(False)), C(True)))
    observed = L([("observation", call("measure", V("candidate"), V("context")))],
        T(G(V("observation"), "/accepted"), L([
            ("existing", Filter(G(V("archive"), "/cells"), Q("eq", G(V("item"), "/key"), G(measured, "/key"))))],
            T(Q("gt", Len(V("existing")), C(0)), Merge(V("archive"), R(cells=Map(G(V("archive"), "/cells"),
                T(Q("eq", G(V("old"), "/key"), G(measured, "/key")), replace_elite, V("old")), "old"),
                accepted=Z("add", G(V("archive"), "/accepted"), C(1)))),
                T(Q("lt", Len(G(V("archive"), "/cells")), C(bounds["maximumCells"])),
                    Merge(V("archive"), R(cells=Concat(G(V("archive"), "/cells"), List(cell)), accepted=Z("add", G(V("archive"), "/accepted"), C(1)))),
                    Merge(V("archive"), R(capacityReached=C(True)))))),
            Merge(V("archive"), R(unavailable=Concat(G(V("archive"), "/unavailable"), List(R(
                candidate=G(V("candidate"), "/index"), seed=G(V("candidate"), "/seed"), reason=G(V("observation"), "/error"))))))))
    define("observe", ["archive", "candidate", "context"], L([
        ("archive", Merge(V("archive"), R(observations=Z("add", G(V("archive"), "/observations"), C(1)))))], T(valid, observed, V("archive"))))
    define("observe-population", ["archive", "population", "context"],
        Fold(V("population"), V("archive"), call("observe", V("acc"), V("item"), V("context"))))

    # Connected region enumeration retains only the admitted bounded frontier.
    # Truncation is reported; it is never represented as exhaustive matching.
    targets = lambda edge: Map(Entries(G(edge, "/ports")), G(At(V("item"), C(1)), "/object", At(V("item"), C(1))))
    define("targets", ["edge"], targets(V("edge")))
    nodes = keys(G(V("graph"), "/nodes"))
    well_formed = Both(Q("gt", Len(nodes), C(0)), Q("le", Len(nodes), C(bounds["maximumGraphNodes"])),
        Q("eq", Len(Filter(Entries(G(V("graph"), "/relations")), Both(Q("gt", Len(G(At(V("item"), C(1)), "/ports")), C(0)),
            Q("eq", Len(Filter(call("targets", At(V("item"), C(1))), Q("in", V("item"), nodes))), Len(call("targets", At(V("item"), C(1)))))))), Len(Entries(G(V("graph"), "/relations")))))
    define("graph-valid", ["graph"], well_formed)
    adjacent = unique(Fold(Entries(G(V("graph"), "/relations")), C([]), L([("targets", call("targets", At(V("edge"), C(1))))],
        T(Q("gt", Len(Filter(V("targets"), Q("in", V("item"), V("region")))), C(0)), Concat(V("acc"), V("targets")), V("acc"))), "edge"))
    define("adjacent", ["graph", "region"], Filter(adjacent, neg(Q("in", V("item"), V("region")))))
    # A region is a set. Canonical ordering prevents two traversal histories
    # from consuming separate frontier slots for the same connected region.
    growth = unique(Fold(G(V("growth"), "/frontier"), C([]), Concat(V("acc"),
        Map(call("adjacent", V("graph"), V("region")),
            {"op": "sort", "order": "canonical", "value": unique(Concat(V("region"), List(V("item"))))})), "region"))
    grow = L([("next", growth), ("remaining", Z("sub", C(bounds["maximumRegions"]), Len(G(V("growth"), "/regions")))),
        ("kept", take(V("next"), V("remaining")))], R(frontier=V("kept"), regions=Concat(G(V("growth"), "/regions"), V("kept")),
            truncated=Either(G(V("growth"), "/truncated"), Q("gt", Len(V("next")), V("remaining")))))
    define("regions", ["graph"], L([("singletons", Map(nodes, List(V("item")))),
        ("kept", take(V("singletons"), C(bounds["maximumRegions"])))],
        Fold(Range(C(1), C(bounds["maximumRegionNodes"])), R(frontier=V("kept"), regions=V("kept"),
            truncated=Q("gt", Len(V("singletons")), C(bounds["maximumRegions"]))),
            T(Q("eq", Len(G(V("growth"), "/frontier")), C(0)), V("growth"), grow), "size", "growth")))
    internal = Filter(Entries(G(V("graph"), "/relations")), Q("eq", Len(Filter(call("targets", At(V("edge"), C(1))),
        Q("in", V("item"), V("region")))), Len(call("targets", At(V("edge"), C(1))))), "edge")
    crossing = Filter(Entries(G(V("graph"), "/relations")), L([("targets", call("targets", At(V("edge"), C(1))))],
        Both(Q("gt", Len(Filter(V("targets"), Q("in", V("item"), V("region")))), C(0)),
            Q("lt", Len(Filter(V("targets"), Q("in", V("item"), V("region")))), Len(V("targets"))))), "edge")
    define("region", ["graph", "region"], L([("internal", internal), ("crossing", crossing),
        ("boundary", unique(Filter(Fold(V("crossing"), C([]), Concat(V("acc"), call("targets", At(V("edge"), C(1)))), "edge"),
            Q("in", V("item"), V("region")))))],
        R(nodes=V("region"), internal=V("internal"), crossing=V("crossing"), boundary=V("boundary"),
            interior=Filter(V("region"), neg(Q("in", V("item"), V("boundary")))))))
    define("boundary-role", ["graph", "region", "node"], R(id=V("node"), native=At(G(V("graph"), "/nodes"), V("node")),
        interfaces=Map(Filter(G(V("region"), "/crossing"), Q("in", V("node"), call("targets", At(V("item"), C(1))))),
            R(relation=At(V("edge"), C(1)), ports=Filter(Entries(G(At(V("edge"), C(1)), "/ports")),
                Q("eq", G(At(V("item"), C(1)), "/object", At(V("item"), C(1))), V("node")))), "edge")))
    matching_functions(functions, prefix + "ports")

    # The remaining functions below share this exact archive and graph scope.
    _crossover_functions(functions, methodology, namespace, call, define, policy)
    _reproduction_functions(functions, methodology, namespace, call, define, policy, invoke, profile_id)
    _selection_functions(functions, call, define, policy, invoke,
                         broad=methodology.get("selectionPolicy", {}).get("phaseOnePopulation") == 15, written=written)
    return functions


def _crossover_functions(functions, methodology, namespace, call, define, policy):
    """Replace one real connected interior while preserving its live ports."""
    neg = lambda value: {"op": "not", "value": value}
    keys = lambda value: {"op": "keys", "value": value}
    digest = lambda value: {"op": "digest", "domain": "Methodology-crossover-native/v1", "value": value}
    crossover = policy["crossover"]
    bounds = policy["bounds"]
    costs = Map(G(V("donorRegion"), "/boundary"), Map(G(V("recipientRegion"), "/boundary"), L([
        ("sourceRole", call("boundary-role", V("donor"), V("donorRegion"), V("sourceId"))),
        ("targetRole", call("boundary-role", V("recipient"), V("recipientRegion"), V("targetId")))],
        T(deepcopy(crossover["compatible"]), L([("cost", deepcopy(crossover["cost"]))],
            Require(Q("ge", V("cost"), C(0.0)), V("cost"), "nonnegative-owned-crossover-interface-cost")), C(None))), "targetId"), "sourceId")
    boundary_map = Obj(Map(Range(C(0), Len(G(V("donorRegion"), "/boundary"))),
        List(At(G(V("donorRegion"), "/boundary"), V("row")),
            At(G(V("recipientRegion"), "/boundary"), At(G(V("assignment"), "/columns"), V("row")))), "row"))

    def fresh(role, kind):
        return {"op": "identity", "namespace": C(namespace), "stream": "methodology-crossover-" + kind,
            "seed": R(seed=V("seed"), source=V("sourceDigest"), recipientRegion=G(V("recipientRegion"), "/nodes"),
                donorRegion=G(V("donorRegion"), "/nodes"), role=role)}

    internal_map = Obj(Map(G(V("donorRegion"), "/interior"), List(V("item"), fresh(V("item"), "node"))))
    mapped_nodes = Obj(Map(G(V("donorRegion"), "/interior"), List(At(V("mapping"), V("node")),
        Merge(At(G(V("donor"), "/nodes"), V("node")), R(id=At(V("mapping"), V("node"))))), "node"))
    rewritten_ports = Obj(Map(Entries(G(At(V("edge"), C(1)), "/ports")), L([
        ("port", At(V("portEntry"), C(1))), ("old", G(V("port"), "/object", V("port"))),
        ("new", At(V("mapping"), V("old")))], List(At(V("portEntry"), C(0)),
            T(Q("eq", V("port"), V("old")), V("new"), Merge(V("port"), R(object=V("new")))))), "portEntry"))
    mapped_relations = Obj(Map(G(V("donorRegion"), "/internal"), L([("id", fresh(At(V("edge"), C(0)), "relation"))],
        List(V("id"), Merge(At(V("edge"), C(1)), R(id=V("id"), ports=rewritten_ports)))), "edge"))
    removed_relations = Map(G(V("recipientRegion"), "/internal"), At(V("item"), C(0)))
    retained_nodes = Obj(Filter(Entries(G(V("recipient"), "/nodes")), neg(Q("in", At(V("item"), C(0)), G(V("recipientRegion"), "/interior")))))
    retained_relations = Obj(Filter(Entries(G(V("recipient"), "/relations")), neg(Q("in", At(V("item"), C(0)), V("removedRelations")))))
    interface = Map(Range(C(0), Len(G(V("donorRegion"), "/boundary"))), R(
        donor=At(G(V("donorRegion"), "/boundary"), V("row")),
        recipient=At(G(V("recipientRegion"), "/boundary"), At(G(V("assignment"), "/columns"), V("row"))),
        cost=At(At(V("costs"), V("row")), At(G(V("assignment"), "/columns"), V("row")))), "row")
    graft = L([("sourceDigest", digest(R(recipient=V("recipient"), donor=V("donor")))),
        ("assignment", T(Q("eq", Len(V("costs")), C(0)), R(columns=C([]), cost=C(0.0)), {"op": "linear.assign", "costs": V("costs")})),
        ("mapping", Merge(boundary_map, internal_map)), ("newNodes", mapped_nodes), ("newRelations", mapped_relations),
        ("removedRelations", removed_relations), ("retainedNodes", retained_nodes), ("retainedRelations", retained_relations)],
        Require(Both(
            Q("eq", Len(Filter(keys(V("newNodes")), Q("in", V("item"), keys(G(V("recipient"), "/nodes"))))), C(0)),
            Q("eq", Len(Filter(keys(V("newRelations")), Q("in", V("item"), keys(G(V("recipient"), "/relations"))))), C(0)),
            Q("eq", Len(Filter(Entries(V("retainedRelations")), Q("gt", Len(Filter(call("targets", At(V("item"), C(1))),
                Q("in", V("item"), G(V("recipientRegion"), "/interior")))), C(0)))), C(0))),
            L([("native", Merge(V("recipient"), R(nodes=Merge(V("retainedNodes"), V("newNodes")),
                relations=Merge(V("retainedRelations"), V("newRelations")))))],
                Require(call("graph-valid", V("native")), R(available=C(True), native=V("native"),
                    witness=R(kind=C("port-preserving-connected-subgraph-crossover"), parents=V("sourceDigest"),
                        recipientRegion=G(V("recipientRegion"), "/nodes"), donorRegion=G(V("donorRegion"), "/nodes"),
                        interface=interface, mapping=V("mapping"), removedInterior=G(V("recipientRegion"), "/interior"),
                        retainedContextDigest=digest(R(nodes=V("retainedNodes"), relations=V("retainedRelations"))),
                        danglingEdges=C(False), canonicalMutation=C(False), hardConstraints=C("requires-actual-construction-and-validation"))),
                    "crossover-result-has-actual-closed-native-incidence")), "crossover-preserves-context-and-fresh-internal-identities"))
    pair = L([("recipientRegion", call("region", V("recipient"), V("recipientNodes"))),
        ("donorRegion", call("region", V("donor"), V("donorNodes")))],
        Require(Both(Q("eq", Len(G(V("recipientRegion"), "/boundary")), Len(G(V("donorRegion"), "/boundary"))),
            Q("gt", Len(G(V("recipientRegion"), "/interior")), C(0)),
            Q("gt", Len(G(V("donorRegion"), "/interior")), C(0))), L([
            ("costs", costs), ("feasibility", call("ports.feasibility", V("costs"), Len(G(V("recipientRegion"), "/boundary"))))],
            Require(G(V("feasibility"), "/feasible"), graft, "actual-typed-crossover-boundary-bijection")),
            "crossover-interface-cardinality"))
    define("cross-pair", ["recipient", "donor", "recipientNodes", "donorNodes", "seed", "context"], pair)
    attempt = L([
        ("attemptSeed", R(seed=V("seed"), attempt=V("attemptIndex"))),
        ("recipientNodes", Call("draw", G(V("recipientRegions"), "/regions"), R(seed=V("attemptSeed"), side=C("recipient")), C(0))),
        ("donorNodes", Call("draw", G(V("donorRegions"), "/regions"), R(seed=V("attemptSeed"), side=C("donor")), C(0))),
        ("attempt", {"op": "attempt", "value": call("cross-pair", V("recipient"), V("donor"), V("recipientNodes"), V("donorNodes"), V("attemptSeed"), V("context"))})],
        R(result=T(G(V("attempt"), "/accepted"), G(V("attempt"), "/value"), C(None)),
            attempts=Concat(G(V("search"), "/attempts"), List(R(recipient=V("recipientNodes"), donor=V("donorNodes"),
                accepted=G(V("attempt"), "/accepted"), rejection=G(V("attempt"), "/error"))))))
    search = G({"op": "iterate", "initial": R(result=C(None), attempts=C([])),
        "condition": Q("eq", G(V("search"), "/result"), C(None)), "body": attempt,
        "maximum": C(bounds["maximumCrossovers"]), "stateName": "search", "indexName": "attemptIndex"}, "/state")
    define("crossover", ["recipient", "donor", "seed", "context"],
        T(Both(call("graph-valid", V("recipient")), call("graph-valid", V("donor"))), L([
            ("recipientRegions", call("regions", V("recipient"))), ("donorRegions", call("regions", V("donor"))), ("search", search)],
            Merge(T(Q("ne", G(V("search"), "/result"), C(None)), G(V("search"), "/result"),
                R(available=C(False), native=C(None), state=C("no-compatible-crossover-within-owned-search"))),
                R(attempts=G(V("search"), "/attempts"), regionsTruncated=Either(G(V("recipientRegions"), "/truncated"), G(V("donorRegions"), "/truncated"))))),
            R(available=C(False), native=C(None), state=C("native-crossover-graph-unavailable-or-outside-grant"), attempts=C([]))))


def _reproduction_functions(functions, methodology, namespace, call, define, policy, invoke, profile_id=None):
    """Allocate real attempts, then cross and mutate actual archived parents."""
    digest = lambda domain, value: {"op": "digest", "domain": "Methodology-archive-" + domain + "/1", "value": value}
    cohort = lambda candidate: digest("frozen-cohort", R(bindings=G(candidate, "/bindings"), controls=G(candidate, "/controls")))
    graph_path = policy["crossover"]["graphPath"]

    def replace_graph(native, graph):
        return {"op": "patch", "value": native, "changes": [
            {"path": graph_path, "expected": G(native, graph_path), "replacement": graph}]}

    # Inline the same owned DPO productions used by the Methodology's ordinary
    # rewrite export. An expected absent match may be rejected; resource errors
    # and interrupted execution are never caught as an infeasible mutation.
    rewrite_method = deepcopy(methodology)
    rewrite_method["rules"] = {name: keyed(methodology["rules"])[name] for name in policy["mutations"]["rules"]}
    rewrite = compile_dpo(rewrite_method, namespace)
    for name, function in rewrite["functions"].items():
        if name in functions and functions[name] != function:
            fail("native_function_collision", "Archive rule mutation cannot shadow an existing owned operation", function=name)
        functions[name] = deepcopy(function)
    define("rewrite", ["rewriteRequest"], _inputs(rewrite["body"], V("rewriteRequest")))
    selected_rule = Call("draw", C(policy["mutations"]["rules"]), R(seed=V("seed"), purpose=C("rule-mutation")), C(0))
    mutation = L([("rule", selected_rule), ("attempt", {"op": "attempt", "value": call("rewrite", R(
        state=G(V("native"), graph_path), rule=V("rule"), seed=R(seed=V("seed"), purpose=C("rule-mutation")),
        requiredConcepts=Map(V("bindings"), G(V("item"), "/identity"))))})],
        R(native=T(G(V("attempt"), "/accepted"), replace_graph(V("native"), G(V("attempt"), "/value/native")), V("native")),
            trace=R(kind=C("owned-DPO-rule-mutation"), rule=V("rule"), applied=G(V("attempt"), "/accepted"),
                witness=G(V("attempt"), "/value", C(None)), rejection=G(V("attempt"), "/error"))))
    define("mutate-rule", ["native", "bindings", "seed"], T(Q("ne", G(V("native"), graph_path, C(None)), C(None)), mutation,
        R(native=V("native"), trace=R(kind=C("owned-DPO-rule-mutation"), applied=C(False), state=C("native-graph-unavailable")))))

    parameter_dispatch = Require(C(False), C(None), "actual-owned-native-parameter-choice")
    parameters = policy["mutations"]["parameters"]
    for index in reversed(range(len(parameters))):
        parameter = parameters[index]
        random = At(G({"op": "random", "seed": V("seed"), "shape": C([1]), "distribution": "uniform",
            "stream": "methodology-parameter-mutation/" + str(index)}, "/values"), C(0))
        # The retained profile supplies only independently released learning.
        # Native mutation handles explicit authored alignments, independently
        # observed nonlinear correspondences, and ordinary scalar fallback.
        body = L([("random",random)], {"op":"intervention.mutate-aligned","native":V("native"),
            "parameters":C(parameter),"input":V("random"),"learned":V("learned")})
        parameter_dispatch = T(Q("eq", V("parameter"), C(index)), body, parameter_dispatch)
    # Reuse an observed variable frontier to explore a previously unmeasured
    # mutable native field. The allowed mutation laws and intervals still
    # belong to the Methodology; a discovery never creates a new control or
    # replaces an independent score. Retain ordinary exploration as well.
    focus_paths = Map(Filter(G(V("discovery"), "/variables", C([])), Both(
        Q("eq", G(V("item"), "/declaredMeasurement"), C(False)),
        Q("eq", G(V("item"), "/scopeMetadataConsistent"), C(True)),
        Q("ne", G(V("item"), "/numericResponse", C(None)), C(None)),
        Either(Q("ne", G(V("item"), "/numericResponse/strongestMixed", C(None)), C(None)),
            Q("gt", Len(Filter(G(V("item"), "/contextualResponses", C([])), G(V("item"), "/contextDependent"))), C(0))))),
        G(V("item"), "/path"))
    eligible_focus = {"op":"intervention.focused","native":V("native"),"parameters":C(parameters),"input":V("focusPaths")}
    retained = G(owned_profile_domain(profile_id, "methodology"), "/learnedVariableSearch", C(None)) if profile_id else C(methodology.get("learnedVariableSearch"))
    learned_indices = {"op": "intervention.eligible", "native": V("native"),
        "parameters": C(parameters), "learned": V("learned")}
    define("mutate-parameter", ["native", "seed", "discovery"], L([
        ("focusPaths", focus_paths), ("focused", eligible_focus),
        ("learned", retained), ("learnedIndices", learned_indices),
        ("allocation", Call("drawIndex", C(3), R(seed=V("seed"), purpose=C("owned-variable-search-allocation")), C(0))),
        ("useLearned", Both(Q("gt", Len(V("learnedIndices")), C(0)), Q("eq", V("allocation"), C(0)))),
        ("useFocus", Both(Q("gt", Len(V("focused")), C(0)), Q("eq", V("allocation"), C(1)))),
        ("parameter", T(V("useLearned"),
            Call("draw", V("learnedIndices"), R(seed=V("seed"), purpose=C("retained-variable-mutation")), C(0)),
            T(V("useFocus"), Call("draw", V("focused"), R(seed=V("seed"), purpose=C("observed-variable-mutation")), C(0)),
                Call("drawIndex", C(len(parameters)), R(seed=V("seed"), purpose=C("parameter-mutation")), C(0))))),
        ("mutation", parameter_dispatch)],
        Merge(V("mutation"), R(trace=Merge(G(V("mutation"), "/trace"), R(
            variableFocused=V("useFocus"), retainedLearningFocused=V("useLearned"),
            retainedLearningEpisodes=G(V("learned"), "/episodes", C([])),
            observedLattice=G(V("discovery"), "/latticeDigest", C(None)), independentAcceptance=C(False)))))))

    eligible = Filter(G(V("archive"), "/cells"), Q("eq", G(V("cell"), "/cohort"), cohort(V("candidate"))), "cell")
    least = Fold(V("cells"), G(At(V("cells"), C(0)), "/allocated"),
        T(Q("lt", G(V("item"), "/allocated"), V("minimum")), G(V("item"), "/allocated"), V("minimum")), accumulator="minimum")
    selected = Call("draw", Filter(V("cells"), Q("eq", G(V("item"), "/allocated"), V("least"))),
        R(seed=V("seed"), purpose=C("underexplored-feasible-bin")), C(0))
    allocated = L([("least", least), ("target", selected),
        ("donors", Filter(V("cells"), Q("ne", G(V("item"), "/nativeStateDigest"), G(V("target"), "/nativeStateDigest")))),
        ("donor", T(Q("gt", Len(V("donors")), C(0)), G(Call("draw", V("donors"),
            R(seed=V("seed"), purpose=C("compatible-cohort-donor")), C(0)), "/elite"), C(None)))],
        R(archive=Merge(V("archive"), R(cells=Map(G(V("archive"), "/cells"),
            T(Q("eq", G(V("item"), "/key"), G(V("target"), "/key")), Merge(V("item"), R(allocated=Z("add", G(V("item"), "/allocated"), C(1)))), V("item"))),
            attempts=Z("add", G(V("archive"), "/attempts"), C(1)))),
            target=R(key=G(V("target"), "/key"), measurements=G(V("target"), "/measurements"),
                allocatedBefore=G(V("target"), "/allocated"), feasible=C(True), meaning=C("previously-constructed-native-bin")),
            parent=G(V("target"), "/elite"), donor=V("donor")))
    define("allocate", ["archive", "candidate", "seed"], L([("cells", eligible)],
        T(Q("gt", Len(V("cells")), C(0)), allocated,
            R(archive=Merge(V("archive"), R(attempts=Z("add", G(V("archive"), "/attempts"), C(1)))),
                target=C(None), parent=V("candidate"), donor=C(None)))))

    crossing = T(Both(Q("ne", V("donor"), C(None)), Q("ne", G(V("native"), graph_path, C(None)), C(None)),
        Q("ne", G(G(V("donor"), "/native"), graph_path, C(None)), C(None))),
        call("crossover", G(V("native"), graph_path), G(G(V("donor"), "/native"), graph_path),
            R(seed=V("seed"), purpose=C("connected-native-crossover")), V("context")),
        R(available=C(False), native=C(None), state=C("second-compatible-native-parent-unavailable"), attempts=C([])))
    realized = L([("cross", crossing),
        ("crossed", T(G(V("cross"), "/available"), replace_graph(V("native"), G(V("cross"), "/native")), V("native"))),
        ("rule", call("mutate-rule", V("crossed"), G(V("parent"), "/bindings"), V("seed"))),
        ("parameter", call("mutate-parameter", G(V("rule"), "/native"), V("seed"),
            G(V("parent"), "/integrationEvidence/variableDiscovery", C(None)))),
        ("verification", invoke("methodology.validate", R(native=G(V("parameter"), "/native"), context=Merge(V("context"), R(
            bindings=G(V("parent"), "/bindings"), controls=G(V("parent"), "/controls"), archiveReproduction=C(True))))))],
        R(available=G(V("verification"), "/result/valid"), native=T(G(V("verification"), "/result/valid"), G(V("parameter"), "/native"), C(None)),
            proposedNative=G(V("parameter"), "/native"), parents=R(
                recipient=digest("native-design", R(native=G(V("parent"), "/native"), bindings=G(V("parent"), "/bindings"), controls=G(V("parent"), "/controls"))),
                donor=T(Q("eq", V("donor"), C(None)), C(None), digest("native-design", R(native=G(V("donor"), "/native"), bindings=G(V("donor"), "/bindings"), controls=G(V("donor"), "/controls"))))),
            target=V("target"), crossover=V("cross"), mutations=List(G(V("rule"), "/trace"), G(V("parameter"), "/trace")),
            validation=G(V("verification"), "/result"), validationReceipt=G(V("verification"), "/receipt"),
            integration=C("requires-same-seed-all-subset-reconstruction"), canonicalMutation=C(False)))
    define("reproduce", ["parent", "donor", "target", "seed", "context"], L([("native", G(V("parent"), "/native", C(None)))],
        T(Q("ne", V("native"), C(None)), realized,
            R(available=C(False), native=C(None), proposedNative=C(None), parents=C(None), target=V("target"),
                state=C("fresh-construction-required"), crossover=C(None), mutations=C([]), validation=C(None),
                validationReceipt=C(None), canonicalMutation=C(False)))))


def _selection_functions(functions, call, define, policy, invoke, *, broad=False, written=False):
    """Explore whole sets before quality comparison, retaining a real frontier."""
    bounds = policy["bounds"]
    digest = lambda domain, value: {"op": "digest", "domain": "Methodology-archive-" + domain + "/1", "value": value}
    cohort = lambda candidate: digest("frozen-cohort", R(bindings=G(candidate, "/bindings"), controls=G(candidate, "/controls")))
    observed = L([("measurement", call("measure", V("candidate"), V("context")))],
        T(G(V("measurement"), "/accepted"), Merge(G(V("measurement"), "/value"), R(candidate=V("candidate"))), C(None)))
    eligible = Filter(Concat(V("population"), Map(G(V("archive"), "/cells"), G(V("item"), "/elite"))), Both(
        Q("ne", G(V("item"), "/native", C(None)), C(None)), Q("eq", G(V("item"), "/validation/valid", C(False)), C(True)),
        Q("eq", G(V("item"), "/integrationEvidence/valid", C(False)), C(True))))
    pool = {"op": "unique", "key": G(V("item"), "/nativeDigest"),
        "value": Filter(Map(eligible, observed, "candidate"), Q("ne", V("item"), C(None)))}
    choices = Map(V("population"), Map(Filter(Range(C(0), Len(V("pool"))),
        Q("eq", G(At(V("pool"), V("item")), "/cohort"), cohort(V("slot")))), V("item")), "slot")
    # Only a previous search within this same pinned request may supply the
    # incumbent. An explored generation or a MAP-Elites cell replacement
    # cannot invalidate an already checked population.
    define("select-initial", ["archive", "population", "context", "incumbent"], L([("pool", pool), ("choices", choices),
        ("missing", Map(Filter(Range(C(0), Len(V("choices"))), Q("eq", Len(At(V("choices"), V("item"))), C(0))), V("item")))],
        R(pool=V("pool"), choices=V("choices"), frontier=T(Q("eq", Len(V("missing")), C(0)), C([[]]), C([])),
            examined=C(0), compared=C(0), best=V("incumbent"), comparisons=C([]), complete=Q("gt", Len(V("missing")), C(0)),
            blocked=C(None), unavailableSlots=V("missing"), requested=Len(V("population")),
            state=T(Q("gt", Len(V("missing")), C(0)),
                T(Q("eq", V("incumbent"), C(None)), C("no-admissible-native-design-for-frozen-slot"), C("retained-native-population")),
                C("joint-population-search")))))

    selected = Map(V("node"), Merge(G(At(G(V("search"), "/pool"), V("choice")), "/candidate"), R(index=V("index"))), "choice")
    # Cohort-bound candidate digests retain the origin of each alternative.
    # Within one output population, distinct cohorts cannot make an identical
    # actual construction count twice. Use a second, native-only identity.
    selected_digests = Map(V("node"), G(At(G(V("search"), "/pool"), V("item")), "/nativeDigest"))
    selected_native = Map(V("node"), G(At(G(V("search"), "/pool"), V("item")), "/nativeStateDigest"))
    costs = Map(V("node"), G(At(G(V("search"), "/pool"), V("item")), "/qualityCost"))
    # Broad's weakest design cannot be hidden by stronger neighbours.
    # Among admissible populations prefer the lowest worst predicted cost,
    # then compare exact sums. Only a genuine quality tie can be decided
    # by the authored preference observations of the admitted candidates.
    total_order = {"op": "numeric.compare-sums", "left": V("costs"),
        "right": G(V("search"), "/best/qualityCosts")}
    total_better = Q("lt", total_order, C(0))
    if broad:
        worst = lambda values: Fold(values, At(values, C(0)),
            T(Q("gt", V("item"), V("acc")), V("item"), V("acc")))
        our_worst = worst(V("costs"))
        their_worst = worst(G(V("search"), "/best/qualityCosts"))
        same_worst = Q("eq", our_worst, their_worst)
        prefer = Either(Q("lt", our_worst, their_worst), Both(same_worst, total_better))
    else:
        same_worst, prefer = C(True), total_better
    preference = []
    explanation = {}
    if written:
        # Only evaluate a tie on a validated population and a real incumbent.
        preference.append(("writtenPreference", T(Both(V("admissible"),
            Q("ne", G(V("search"), "/best"), C(None))),
            T(Both(same_worst, Q("eq", total_order, C(0))),
              _preference_dominance(V("population"), G(V("search"), "/best/population"), population=True), C(False)),
            C(False))))
        prefer = Either(prefer, V("writtenPreference"))
        explanation["writtenPreferenceTieBreak"] = V("writtenPreference")
    comparison = L([("population", selected),
        ("validation", invoke("methodology.population", R(candidates=V("population"), requested=G(V("search"), "/requested")))),
        ("admissible", Q("eq", G(V("validation"), "/result/state"), C("native-predicates-satisfied"))),
        ("costs", costs), *preference,
        ("better", Both(V("admissible"), Either(Q("eq", G(V("search"), "/best"), C(None)), prefer)))],
        Merge(V("search"), R(frontier=V("remaining"), examined=Z("add", G(V("search"), "/examined"), C(1)),
            compared=Z("add", G(V("search"), "/compared"), C(1)), complete=Q("eq", Len(V("remaining")), C(0)),
            best=T(V("better"), R(population=V("population"), validation=G(V("validation"), "/result"),
                validationReceipt=G(V("validation"), "/receipt"), qualityCosts=V("costs"), nativeDigests=selected_digests), G(V("search"), "/best")),
            comparisons=Concat(G(V("search"), "/comparisons"), List(R(nativeDigests=selected_digests, admissible=V("admissible"),
                qualityCompared=V("admissible"), qualityCosts=T(V("admissible"), V("costs"), C(None)),
                receipt=G(V("validation"), "/receipt"), failures=G(V("validation"), "/result/failures"), **explanation))))))
    alternatives = Filter(At(G(V("search"), "/choices"), Len(V("node"))),
        {"op": "not", "value": Q("in", G(At(G(V("search"), "/pool"), V("item")), "/nativeStateDigest"), selected_native)})
    children = Map(V("alternatives"), Concat(V("node"), List(V("item"))))
    expand = L([("alternatives", alternatives)],
        T(Q("le", Z("add", Len(V("alternatives")), Len(V("remaining"))), C(bounds["maximumSelectionFrontier"])),
            L([("frontier", Concat(children, V("remaining")))], Merge(V("search"), R(frontier=V("frontier"),
                examined=Z("add", G(V("search"), "/examined"), C(1)), complete=Q("eq", Len(V("frontier")), C(0))))),
            Merge(V("search"), R(blocked=C("joint-population-frontier-bound"), complete=C(False)))))
    step = L([("node", At(G(V("search"), "/frontier"), C(0))),
        ("remaining", Filter(G(V("search"), "/frontier"), Q("gt", V("index"), C(0))))],
        T(Q("eq", Len(V("node")), G(V("search"), "/requested")), comparison, expand))
    define("select-step", ["search"], T(Either(G(V("search"), "/complete"), Q("ne", G(V("search"), "/blocked"), C(None))), V("search"),
        T(Q("ge", G(V("search"), "/examined"), C(bounds["maximumSelectionStates"])),
            Merge(V("search"), R(blocked=C("joint-population-state-bound"), complete=C(False))), step)))
    define("select-batch", ["search"], G({"op": "iterate", "initial": V("search"),
        "condition": Both({"op": "not", "value": G(V("selectionSearch"), "/complete")}, Q("eq", G(V("selectionSearch"), "/blocked"), C(None))),
        "body": call("select-step", V("selectionSearch")), "maximum": C(bounds["maximumSelectionStates"]),
        "stateName": "selectionSearch", "indexName": "selectionStep"}, "/state"))




