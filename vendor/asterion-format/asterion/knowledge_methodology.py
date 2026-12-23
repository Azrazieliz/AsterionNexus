"""Portable Methodology role fitting and constrained joint construction.

Each Methodology owns its role vocabulary, compatibility law, actual native
costs, joint constraints, materialization and source evidence. Generic matching
and nonlinear minimization do not replace its learned proposal intelligence or
the required independent artistic evaluation.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    fail, owned_profile_domain,
)
from .knowledge_scene import scene_math, compile_solver


def matching_functions(functions, prefix="methodology.roles"):
    """Find an actual augmenting matching or retain a Hall deficiency witness.

    This feasibility pass lets an expected role incompatibility return native
    evidence before minimum-cost assignment. It never catches resource errors
    or replaces an infeasible constraint with a high numeric penalty.
    """
    call = lambda name, *args: Call(prefix + "." + name, *args)
    define = lambda name, parameters, body: functions.update({prefix + "." + name: {"parameters": parameters, "body": body}})
    replace = lambda matching: Map(Range(C(0), Len(matching)), T(Q("eq", V("target"), V("column")), V("role"), At(matching, V("target"))), "target")
    child = L([("visited", Concat(G(V("search"), "/seen"), List(V("column")))),
        ("occupant", At(G(V("search"), "/matching"), V("column"))),
        ("child", T(Q("lt", V("occupant"), C(0)), R(found=C(True), matching=G(V("search"), "/matching"), seen=V("visited")),
            call("augment", V("occupant"), V("costs"), G(V("search"), "/matching"), V("visited"))))],
        T(G(V("child"), "/found"), R(found=C(True), matching=replace(G(V("child"), "/matching")), seen=G(V("child"), "/seen")),
            Merge(V("search"), R(seen=G(V("child"), "/seen")))))
    step = T(Either(Q("in", V("column"), G(V("search"), "/seen")),
        Q("eq", At(At(V("costs"), V("role")), V("column")), C(None))), V("search"), child)
    augment = Fold(Range(C(0), Len(V("matching"))), R(found=C(False), matching=V("matching"), seen=V("seen")),
        T(G(V("search"), "/found"), V("search"), step), "column", "search")
    define("augment", ["role", "costs", "matching", "seen"], augment)
    deficiency = R(roles={"op": "unique", "value": Concat(List(V("role")),
        Filter(Map(G(V("attempt"), "/seen"), At(G(V("state"), "/matching"), V("item"))), Q("ge", V("item"), C(0))))},
        targets=G(V("attempt"), "/seen"), meaning=C("strictly-more-required-roles-than-reachable-native-targets"))
    iteration = L([("attempt", call("augment", V("role"), V("costs"), G(V("state"), "/matching"), C([])))],
        T(G(V("attempt"), "/found"), R(feasible=C(True), matching=G(V("attempt"), "/matching"), deficiency=C(None)),
            R(feasible=C(False), matching=G(V("state"), "/matching"), deficiency=deficiency)))
    initial = R(feasible=C(True), matching=Map(Range(C(0), V("targets")), C(-1)), deficiency=C(None))
    feasible = Fold(Range(C(0), Len(V("costs"))), initial,
        T(G(V("state"), "/feasible"), iteration, V("state")), "role", "state")
    define("feasibility", ["costs", "targets"], Require(Both(Q("ge", V("targets"), C(0)),
        Q("eq", Len(Filter(V("costs"), Q("eq", Len(V("item")), V("targets")))), Len(V("costs")))), feasible,
        "actual-native-role-cost-incidence"))


def distinct_slot_pools(functions):
    """Compile feasibility for an explicitly distinct local selector only.

    An early wildcard must not steal a later fixed leaf or the last distinct
    representative of several overlapping branches. For k remaining slots,
    a pool with more than k available leaves cannot obstruct a completion:
    after this draw and the other k-1 slots it still has a free member.
    Only tight pools need the actual augmenting-path match. No prior candidate
    contributes to 'used', and we never resample after a construction failure.
    """
    prefix = "methodology.selection"
    matching_functions(functions, prefix)
    available = lambda pool: Filter(pool, {"op": "not", "value": Q("in", V("leaf"), V("used"))}, "leaf")
    costs = Map(V("tight"), Map(V("domain"),
        T(Q("in", V("leaf"), V("pool")), C(0), C(None)), "leaf"), "pool")
    feasibility = lambda matrix: G(Call(prefix + ".feasibility", matrix, Len(V("domain"))), "/feasible")
    without = Map(V("costs"), Map(V("row"),
        T(Q("eq", At(V("domain"), V("index")), V("choice")), C(None), V("item"))), "row")
    functions[prefix + ".eligible"] = {"parameters": ["current", "suffix", "used"], "body": L([
        ("remaining", Map(V("suffix"), available(G(V("later"), "/pool")), "later")),
        ("tight", Filter(V("remaining"), Q("le", Len(V("item")), Len(V("suffix"))))),
        ("domain", {"op": "unique", "value": Fold(V("tight"), C([]), Concat(V("acc"), V("item")))}),
        ("costs", costs)],
        T(feasibility(V("costs")), Filter(available(V("current")),
            Either({"op": "not", "value": Q("in", V("choice"), V("domain"))}, feasibility(without)), "choice"), C([])))}


def assignment_functions(functions, prefix="methodology.roles"):
    """Partition exact compatible assignments without inventing penalty edges.

    Each node fixes a real row prefix and forbids explicit remaining edges.
    Partitioning after a rejected assignment is disjoint and covers every other
    assignment in that node. Unary costs order the search; an unresolved local
    nonlinear fit never proves that an assignment has no admissible realization.
    """
    call = lambda name, *args: Call(prefix + "." + name, *args)
    excluded = Q("gt", Len(Filter(G(V("node"), "/forbidden"), Both(
        Q("eq", G(V("edge"), "/row"), V("row")), Q("eq", G(V("edge"), "/column"), V("column"))), "edge")), C(0))
    fixed = T(Q("lt", V("row"), Len(G(V("node"), "/prefix"))),
        Q("ne", At(G(V("node"), "/prefix"), V("row")), V("column")), C(False))
    matrix = Map(Range(C(0), Len(V("costs"))), Map(Range(C(0), V("targets")),
        T(Either(fixed, excluded), C(None), At(At(V("costs"), V("row")), V("column"))), "column"), "row")
    assignment = T(Q("eq", Len(V("costs")), C(0)), R(columns=C([]), cost=C(0.0), lowerBound=C(0.0), upperBound=C(0.0),
        exactCost=C({"mantissaHex": "0", "binaryExponent": 0}), tieOrder=C("empty-native-role-domain")),
        {"op": "linear.assign", "costs": V("matrix")})
    solved = L([("assignment", assignment)], Merge(V("node"), R(feasible=C(True), assignment=V("assignment"),
        factors=Map(Range(C(0), Len(V("costs"))), At(At(V("costs"), V("row")), At(G(V("assignment"), "/columns"), V("row"))), "row"))))
    functions[prefix + ".solve-node"] = {"parameters": ["costs", "targets", "node"], "body": L([
        ("matrix", matrix), ("feasibility", call("feasibility", V("matrix"), V("targets")))],
        T(G(V("feasibility"), "/feasible"), solved, Merge(V("node"), R(feasible=C(False), feasibility=V("feasibility")))))}
    functions[prefix + ".partition"] = {"parameters": ["node", "row"], "body": R(
        prefix=Map(Range(C(0), V("row")), At(G(V("node"), "/assignment/columns"), V("item"))),
        forbidden=Concat(G(V("node"), "/forbidden"), List(R(row=V("row"), column=At(G(V("node"), "/assignment/columns"), V("row"))))))}
    lower = Q("lt", {"op": "numeric.compare-sums", "left": G(At(V("frontier"), V("candidate")), "/factors"),
        "right": G(At(V("frontier"), V("best")), "/factors")}, C(0))
    functions[prefix + ".least"] = {"parameters": ["frontier"], "body": Require(Q("gt", Len(V("frontier")), C(0)),
        Fold(Range(C(1), Len(V("frontier"))), C(0), T(lower, V("candidate"), V("best")), "candidate", "best"),
        "actual-nonempty-role-assignment-frontier")}


def compile_role_fitting(methodology, profile_id=None, *, task_operation=None, parent_task=None):
    """Search real assignments and solve each retained joint native system.

    Ordinary invocations are bounded by the owned policy. A task may checkpoint
    between exact partitions and fitted assignments without repeating a rejected
    candidate. Its retained frontier is read only from the scheduler's live,
    authenticated context. The Laboratory form additionally binds every input
    to the actual proposal retained by that same task at its preceding boundary.
    A caller-supplied ``continuation`` is never an authority for this search.
    """
    if task_operation is not None and parent_task is not None:
        fail("ambiguous_methodology_task", "A role search has one actual task entry authority")
    resumable = task_operation is not None or parent_task is not None
    specification = methodology["roleFitting"]
    for field in ("sourceRoles", "targetRoles", "compatible", "cost", "jointPredicate"):
        term = specification.get(field)
        if not isinstance(term, dict) or not term.get("op"):
            fail("unacquired_methodology_role_law", "Role fitting requires its actual owned native operation", field=field)
    if not specification.get("scope") or not specification.get("authority") or not specification.get("evidence"):
        fail("unscoped_methodology_role_law", "Joint role fitting needs its actual authority, source evidence and applicability scope")
    search_policy = specification.get("search", {})
    for field in ("maximumAssignments", "maximumPartitionNodes", "maximumFrontierStates"):
        if type(search_policy.get(field)) is not int or not 1 <= search_policy[field] <= (1 << 64) - 1:
            fail("unbounded_methodology_role_search", "Joint fitting requires an actual finite native search grant", field=field)
    # Compare independently materialized feasible alternatives under the SAME
    # owned soft residuals, not taxonomy scores or independent artistic grades.
    alternative_target = search_policy.get("maximumFeasibleAlternatives", min(4, search_policy["maximumAssignments"]))
    if type(alternative_target) is not int or not 1 <= alternative_target <= search_policy["maximumAssignments"]:
        fail("unbounded_methodology_alternative_search", "Feasible alternatives must lie inside the authored assignment budget")
    maximum_steps = search_policy["maximumAssignments"] + search_policy["maximumPartitionNodes"]
    if maximum_steps > (1 << 64) - 1:
        fail("unbounded_methodology_role_search", "The declared joint-search counters exceed their exact native representation")
    functions = scene_math()
    matching_functions(functions)
    assignment_functions(functions)
    for name, function in specification.get("functions", {}).items():
        if name in functions:
            fail("native_function_collision", "Owned Methodology role laws cannot shadow shared mathematical closure definitions", function=name)
        functions[name] = deepcopy(function)
    source = deepcopy(specification["sourceRoles"])
    targets = deepcopy(specification["targetRoles"])
    compatible = deepcopy(specification["compatible"])
    cost = L([("cost", deepcopy(specification["cost"]))], Require(Q("ge", V("cost"), C(0.0)), V("cost"), "actual-nonnegative-native-role-cost"))
    costs = Map(V("sources"), Map(V("targets"), T(compatible, cost, C(None)), "targetRole"), "sourceRole")
    bindings = Map(Range(C(0), Len(V("sources"))), L([("targetIndex", At(G(V("assignment"), "/columns"), V("roleIndex")))],
        R(source=At(V("sources"), V("roleIndex")), target=At(V("targets"), V("targetIndex")),
            cost=At(At(V("costs"), V("roleIndex")), V("targetIndex")), sourceIndex=V("roleIndex"), targetIndex=V("targetIndex"))), "roleIndex")
    compile_solver("methodology.native-fit", specification["continuous"], functions)
    bound_state = Merge(I("/state"), R(roleBindings=V("bindings"), native=I("/native")))
    fit = Call("methodology.native-fit/solve", V("boundState"), I("/context"))
    provenance = R(authority=C(specification["authority"]), scope=C(specification["scope"]), evidence=C(specification["evidence"]))
    joint = T(G(V("fit"), "/verification/hardValid", C(False)), L([
        ("state", V("boundState")), ("native", G(V("fit"), "/native"))],
        {"op": "attempt", "value": deepcopy(specification["jointPredicate"])}),
        R(accepted=C(True), value=C(False), error=C(None)))
    examined = L([("assignment", G(V("node"), "/assignment")), ("bindings", bindings), ("boundState", bound_state),
        ("fit", fit), ("joint", joint)], R(assignment=V("assignment"), roleBindings=V("bindings"), fit=V("fit"),
            jointPredicate=V("joint"), native=G(V("fit"), "/native"), unaryFactors=G(V("node"), "/factors"), accepted=Both(
                Q("ne", G(V("fit"), "/native", C(None)), C(None)),
                G(V("fit"), "/verification/hardValid", C(False)), G(V("joint"), "/accepted"), Q("eq", G(V("joint"), "/value"), C(True))),
            globalInfeasibilityProved=C(False)))
    # Exact sums preserve stable ranking; retain the earlier candidate on ties.
    better = L([("softOrder", {"op": "numeric.compare-sums",
        "left": G(V("examined"), "/fit/verification/softFactors"),
        "right": G(G(V("search"), "/selected"), "/fit/verification/softFactors")})],
        Either(Q("lt", V("softOrder"), C(0)), Both(Q("eq", V("softOrder"), C(0)),
            Q("lt", {"op": "numeric.compare-sums", "left": G(V("examined"), "/unaryFactors"),
                "right": G(G(V("search"), "/selected"), "/unaryFactors")}, C(0)))))
    select_examined = T(G(V("examined"), "/accepted"),
        T(Q("eq", G(V("search"), "/selected"), C(None)), V("examined"),
            T(better, V("examined"), G(V("search"), "/selected"))),
        G(V("search"), "/selected"))
    rest_frontier = Map(Filter(Range(C(0), Len(G(V("search"), "/frontier"))), Q("ne", V("item"), V("chosen"))),
        At(G(V("search"), "/frontier"), V("item")))
    fit_next = L([("chosen", Call("methodology.roles.least", G(V("search"), "/frontier"))),
        ("node", At(G(V("search"), "/frontier"), V("chosen"))), ("examined", examined)],
        Merge(V("search"), R(frontier=rest_frontier, assignments=Z("add", G(V("search"), "/assignments"), C(1)),
            attempts=Concat(G(V("search"), "/attempts"), List(V("examined"))),
            selected=select_examined,
            feasibleAlternatives=Z("add", G(V("search"), "/feasibleAlternatives"), T(G(V("examined"), "/accepted"), C(1), C(0))),
            # Partition even an accepted assignment: a feasible arrangement
            # can still be improved by a different coupled native construction.
            expansion=T(Q("eq", Len(G(V("node"), "/prefix")), Len(V("sources"))), C(None),
                R(node=V("node"), row=Len(G(V("node"), "/prefix")))))))
    partition = L([("expansion", G(V("search"), "/expansion")),
        ("child", Call("methodology.roles.partition", G(V("expansion"), "/node"), G(V("expansion"), "/row"))),
        ("solved", Call("methodology.roles.solve-node", V("costs"), Len(V("targets")), V("child"))),
        ("nextRow", Z("add", G(V("expansion"), "/row"), C(1)))],
        Merge(V("search"), R(partitions=Z("add", G(V("search"), "/partitions"), C(1)),
            expansion=T(Q("lt", V("nextRow"), Len(V("sources"))), Merge(V("expansion"), R(row=V("nextRow"))), C(None)),
            frontier=T(G(V("solved"), "/feasible"), Concat(G(V("search"), "/frontier"), List(V("solved"))), G(V("search"), "/frontier")),
            infeasiblePartitions=T(G(V("solved"), "/feasible"), G(V("search"), "/infeasiblePartitions"),
                Concat(G(V("search"), "/infeasiblePartitions"), List(V("solved")))))))
    blocked = lambda reason: Merge(V("search"), R(blocked=C(reason)))
    advance = T(Q("ne", G(V("search"), "/expansion"), C(None)),
        T(Q("ge", G(V("search"), "/partitions"), C(search_policy["maximumPartitionNodes"])), blocked("partition-search-work-limit"),
            T(Q("ge", Len(G(V("search"), "/frontier")), C(search_policy["maximumFrontierStates"])), blocked("assignment-frontier-memory-limit"), partition)),
        T(Q("ge", G(V("search"), "/assignments"), C(search_policy["maximumAssignments"])), blocked("joint-assignment-work-limit"), fit_next))
    running = Both(Q("lt", G(V("search"), "/feasibleAlternatives"), C(alternative_target)), Q("eq", G(V("search"), "/blocked"), C(None)),
        Either(Q("gt", Len(G(V("search"), "/frontier")), C(0)), Q("ne", G(V("search"), "/expansion"), C(None))))
    context_digest = {"op": "digest", "domain": "owned-Methodology-role-context/v1", "value": R(
        profile=C(profile_id), specification=C(specification), state=I("/state"), native=I("/native"), context=I("/context"))}
    initial = R(frontier=List(V("root")), expansion=C(None), selected=C(None), blocked=C(None),
        assignments=C(0), partitions=C(1), feasibleAlternatives=C(0), attempts=C([]), infeasiblePartitions=C([]))
    if resumable:
        initial = T(Q("eq", V("retained"), C(None)), initial,
            Require(Both(Q("eq", G(V("retained"), "/protocol"), C("asterion.methodology-roles/1")),
                Q("eq", G(V("retained"), "/context"), context_digest)), G(V("retained"), "/search"),
                "authenticated-Methodology-role-frontier-context"))
    loop = {"op": "iterate", "initial": initial, "condition": running, "body": advance,
        "maximum": V("maximumSteps") if resumable else C(maximum_steps), "stateName": "search", "indexName": "searchStep"}
    search = G(V("loop"), "/state")
    trace = R(policy=C(search_policy), examinedAssignments=G(V("search"), "/assignments"), examinedPartitions=G(V("search"), "/partitions"),
        attempts=G(V("search"), "/attempts"), infeasiblePartitions=G(V("search"), "/infeasiblePartitions"),
        frontier=G(V("search"), "/frontier"), expansion=G(V("search"), "/expansion"),
        assignmentEnumerationComplete=Both(Q("eq", Len(G(V("search"), "/frontier")), C(0)), Q("eq", G(V("search"), "/expansion"), C(None))),
        feasibleAlternatives=G(V("search"), "/feasibleAlternatives"), alternativeTarget=C(alternative_target),
        alternativeTargetReached=Q("ge", G(V("search"), "/feasibleAlternatives"), C(alternative_target)),
        blocked=G(V("search"), "/blocked"),
        globalInfeasibilityProved=C(False), globalOptimalityProved=C(False),
        order=C("exact-native-unary-cost-with-stable-partition-ties"),
        selectionCriterion=C("minimum-observed-joint-soft-residual-then-unary-cost; independent-artistic-evaluation-required"),
        continuationAuthority=C("authenticated-durable-task-state" if resumable else "requires-authorized-pinned-task-state"))
    terminal = Either(Q("ge", G(V("search"), "/feasibleAlternatives"), C(alternative_target)),
        Both(Q("eq", Len(G(V("search"), "/frontier")), C(0)), Q("eq", G(V("search"), "/expansion"), C(None))),
        Both(Q("ne", V("selected"), C(None)), Q("ne", G(V("search"), "/blocked"), C(None))))
    result = R(native=T(Q("ne", V("selected"), C(None)), G(V("selected"), "/native"), C(None)),
            roleBindings=T(Q("ne", V("selected"), C(None)), G(V("selected"), "/roleBindings"), C([])),
            fit=T(Q("ne", V("selected"), C(None)), Merge(G(V("selected"), "/fit"), R(roleAssignment=G(V("selected"), "/assignment"),
                jointPredicate=G(V("selected"), "/jointPredicate"), search=V("trace"))), R(search=V("trace"))),
            state=T(Q("ne", V("selected"), C(None)), C("native-joint-role-obligations-satisfied"), C("unresolved-native-role-construction")),
            source=provenance, canonicalMutation=C(False), artisticAcceptance=C("independent-finished-work-evaluation-required"))
    if resumable:
        result = Merge(result, R(terminal=terminal,
            resourceLimit=T(terminal, C(None), T(Q("ne", G(V("search"), "/blocked"), C(None)), G(V("search"), "/blocked"), C("role-search-work-slice"))),
            continuation=T(terminal, C(None), R(protocol=C("asterion.methodology-roles/1"), context=context_digest, search=V("search"),
                incidence=R(sources=V("sources"), targets=V("targets"), costs=V("costs"), root=V("root"))))))
    fitted = L([("loop", loop), ("search", search), ("selected", G(V("search"), "/selected")), ("trace", trace)], result)
    infeasible = R(native=C(None), roleBindings=C([]), fit=R(feasibility=G(V("root"), "/feasibility"), sourceRoles=V("sources"), targetRoles=V("targets"),
        costs=V("costs"), continuousSolvePerformed=C(False)), state=C("incompatible-native-role-incidence"), source=provenance,
        canonicalMutation=C(False), artisticAcceptance=C("independent-finished-work-evaluation-required"))
    if resumable:
        infeasible = Merge(infeasible, R(terminal=C(True), resourceLimit=C(None), continuation=C(None)))
        source = T(Q("eq", V("retained"), C(None)), source, G(V("retained"), "/incidence/sources"))
        targets = T(Q("eq", V("retained"), C(None)), targets, G(V("retained"), "/incidence/targets"))
        costs = T(Q("eq", V("retained"), C(None)), costs, G(V("retained"), "/incidence/costs"))
    root = Call("methodology.roles.solve-node", V("costs"), Len(V("targets")), R(prefix=C([]), forbidden=C([])))
    if resumable:
        root = T(Q("eq", V("retained"), C(None)), root, G(V("retained"), "/incidence/root"))
    body = L([("state", I("/state")), ("native", I("/native")), ("context", I("/context")),
        ("sources", source), ("targets", targets)], Require(Both(
        Q("eq", Len({"op": "unique", "value": Map(V("sources"), G(V("item"), "/id"))}), Len(V("sources"))),
        Q("eq", Len({"op": "unique", "value": Map(V("targets"), G(V("item"), "/id"))}), Len(V("targets")))), L([
            ("costs", costs), ("root", root)],
            T(G(V("root"), "/feasible"), fitted, infeasible)), "independent-native-role-and-target-identities"))
    if profile_id is not None:
        body = L([("current", owned_profile_domain(profile_id, "methodology"))],
            Require(Q("eq", G(V("current"), "/roleFitting"), C(specification)), body, "current-owned-Methodology-role-fitting-closure"))
    if not resumable:
        return Program(body, functions)
    if parent_task is not None:
        retained = G(V("taskContext"), parent_task["continuationPath"])
        expected = G(V("taskContext"), parent_task["requestPath"])
        entry = parent_task["entry"]
        maximum = G(V("taskContext"), parent_task["maximumStepsPath"])
        authority = Both(Q("eq", G(V("taskContext"), "/entry/mechanism"), C(entry)),
            Q("eq", expected, R(state=I("/state"), native=I("/native"), context=I("/context"))))
    else:
        retained = T(Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0)), C(None), G(V("taskContext"), "/continuation"))
        maximum = I("/maximumSteps")
        authority = Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation))
    body = L([("retained", retained), ("maximumSteps", T(Q("lt", maximum, C(maximum_steps)), maximum, C(maximum_steps)))], Require(Both(
        Q("gt", V("maximumSteps"), C(0)),
        Either(Q("eq", V("retained"), C(None)), Both(Q("eq", G(V("retained"), "/protocol", C(None)), C("asterion.methodology-roles/1")),
            Q("eq", G(V("retained"), "/context", C(None)), context_digest)))), body, "pinned-Methodology-role-work-slice"))
    program = Program(body, functions)
    if task_operation is not None:
        program = task_inputs(program)
        authority = Both(authority, Q("eq", G(V("taskContext"), "/request"), I("/request")))
        program["body"] = L([("result", program["body"])], R(protocol=C("asterion.continuation/1"),
            status=T(G(V("result"), "/terminal"), C("completed"), T(Q("eq", G(V("result"), "/resourceLimit"), C("role-search-work-slice")), C("yielded"), C("paused"))),
            phase=G(V("result"), "/state"), nativeState=V("result"), continuation=G(V("result"), "/continuation"), retainedArtifacts=C([])))
    program["body"] = L([("taskContext", {"op": "native.query", "request": C({"operation": "taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")),
            Q("eq", G(V("taskContext"), "/authenticated"), C(True)), authority), program["body"], "live-host-authenticated-Methodology-role-task"))
    return program


def task_inputs(value):
    """Rebind an owned ordinary program to its task's captured request."""
    if isinstance(value, list):
        return [task_inputs(child) for child in value]
    if not isinstance(value, dict) or value.get("op") == "const":
        return value
    if value.get("op") == "input":
        return G(I("/request"), value.get("path", ""))
    return {key: task_inputs(child) for key, child in value.items()}


def compile_fitted_constructor(proposal, fitting, *, prepared=False):
    """Connect actual owned proposal intelligence to joint native correction."""
    invoke = lambda operation, inputs: {"op": "native.invoke", "request": R(operation=C(operation), revision=C("self"), inputs=inputs,
        seed={"op": "digest", "domain": "Methodology-native-call-seed/v1", "bytes": True,
            "value": R(operation=C(operation), seed=G(I("/state"), "/seed", C(None)))})}
    source = invoke(proposal, R(state=I("/state")))
    fit = invoke(fitting, R(state=I("/state"), native=G(V("proposal"), "/result/native"), context=I("/state")))
    result = L([("fitted", fit), ("result", G(V("fitted"), "/result"))],
        R(native=T(Q("eq", G(V("result"), "/state"), C("native-joint-role-obligations-satisfied")),
            Merge(G(V("result"), "/native"), R(jointRoleConstruction=R(result=V("result"), proposalReceipt=G(V("proposal"), "/receipt"),
                fitReceipt=G(V("fitted"), "/receipt")))), C(None)), receiverModified=C(False)))
    fitted = T(Q("eq", G(V("proposal"), "/result/native"), C(None)), R(native=C(None), receiverModified=C(False)), result)
    if prepared:
        fitted = Merge(fitted, R(preparation=G(V("proposal"), "/result/preparation")))
    return Program(L([("proposal", source)], fitted))

