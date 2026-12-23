"""Short E04 bounded inverse load search on one signed original trajectory."""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, Concat, Filter, G, L, Len, List, Map, Merge, Q, R, Require, T, V, Z
from .production_native import native_invocation


def short_inverse_functions(namespace, cycle_operation):
    p = V("prepared")
    art, sampled = G(p, "/artwork"), G(p, "/sampled")
    old, edit, digest = V("signedBoundary"), G(p, "/edit"), G(p, "/sourceSha256")
    updated, targets = V("updated"), V("targets")
    old_loads = V("signedLoads")
    frontier = V("frontier")
    ladder = C([1.0, 0.5, 0.25, 0.125])
    gain = At(ladder, G(frontier, "/gainIndex"))
    actual = V("actual")
    loads = V("trialLoads")
    compact = lambda solved: R(frames=Map(G(solved, "/frames"),
        R(points=G(V("item"), "/points"), velocity=G(V("item"), "/velocity"))))
    load_digest = lambda value: {"op":"digest", "domain":"owned-planar-physical-command/v1", "value":value}
    measured = lambda goal, solved: Call("artwork.physical-target-measurements", art, goal, solved)
    scope = Call("animation.kinematic-scope",
        Call("animation.motion-boundary", Merge(p, R(solved=actual)), digest), old, edit)
    # Track progress on this request's goals; a previous retained target near
    # its permitted tolerance must not hide real improvement on a new goal.
    # All prior and new goals are nonetheless checked again before acceptance.
    def trace(status, scope_passed=C(None), focus=C(None), all_targets=C(None), trial_loads=C(None)):
        return Concat(G(frontier, "/history"), List(R(gain=gain, state=status, exactSignedExteriorObserved=scope_passed,
            measuredScore=focus, allTargetScore=all_targets, replayedLoadDigest=T(
                Q("eq", trial_loads, C(None)), C(None), load_digest(trial_loads)))))
    def advance(status, *, scope_passed=C(None), focus=C(None), all_targets=C(None), trial_loads=C(None), adopt=C(False),
                accepted=C(None), closed=C(False)):
        return Merge(frontier, R(closed=closed, accepted=accepted,
            gainIndex=T(adopt, C(0), Z("add", G(frontier, "/gainIndex"), C(1))),
            best=T(adopt, compact(actual), G(frontier, "/best")),
            bestLoads=T(adopt, loads, G(frontier, "/bestLoads")),
            bestScore=T(adopt, focus, G(frontier, "/bestScore")),
            history=trace(status, scope_passed, focus, all_targets, trial_loads)))

    kept_goal_check = V("keptGoalCheck")
    verified = V("verified")
    score = G(V("focused"), "/score")
    all_score = G(V("measure"), "/score")
    exact = V("inScope")
    adopt = V("better")
    replay = L([
        ("trialLoads", G(V("candidate"), "/loads")),
        ("actual", Call("artwork.replay-physical-loads", p, loads)),
    ], T(G(actual, "/converged"), L([
        ("inScope", scope),
        ("focused", measured(updated, actual)),
        ("measure", measured(targets, actual)),
        ("keptGoalCheck", measured(V("keptGoals"), actual)),
        ("better", Both(exact, G(kept_goal_check, "/passed"), Q("lt", score, G(frontier, "/bestScore")))),
    ], T(Both(adopt, G(V("measure"), "/passed")), L([
        ("verified", Call("artwork.verify-physical-correction", art, targets, actual, loads)),
    ], advance(C("accepted-after-complete-actual-replay"), scope_passed=exact, focus=score, all_targets=all_score,
        trial_loads=loads, accepted=verified, closed=C(True))),
        advance(T(Q("eq", exact, C(False)), C("signed-exterior-or-cut-changed"),
            T(Q("eq", G(kept_goal_check, "/passed"), C(False)), C("retained-target-regressed"),
                T(adopt, C("improved-but-unresolved"), C("no-measured-descent")))),
            scope_passed=exact, focus=score, all_targets=all_score, trial_loads=loads, adopt=adopt))),
        advance(C("native-mechanics-or-contact-unresolved"), trial_loads=loads)))
    trial = L([
        ("direction", Call("artwork.propose-correction-direction", art, sampled, updated, edit, G(frontier, "/best"), gain)),
    ], T(G(V("direction"), "/compatible"), L([
        ("candidate", Call("artwork.combined-physical-correction-candidate", art, sampled, targets, G(frontier, "/bestLoads"),
            G(V("direction"), "/loads"))),
    ], T(G(V("candidate"), "/admitted"), replay, advance(C("outside-enrolled-actuator-envelope")))),
        advance(C("incompatible-exact-kinematic-knots-or-closed-cut"), closed=C(True))))
    best = V("bestResult")
    target_key = lambda row: R(frame=G(row, "/frame"), point=G(row, "/globalPoint"))
    body = L([
        ("header", Call("animation.motion-boundary-header", p, digest)),
        ("authority", Require(Both(Q("eq", G(V("header"), "/authority"), G(old, "/authority")),
            Q("eq", G(V("header"), "/pointRegions"), G(old, "/pointRegions")),
            Q("eq", Len(G(old, "/frames")), Len(G(sampled, "/times")))), C(True),
            "exact-signed-short-inverse-source-Motion-and-clock")),
        ("updated", Call("artwork.admit-targets", art, sampled, G(p, "/controls"), edit)),
        ("newKeys", Map(updated, target_key(V("item")))),
        ("keptGoals", Filter(targets, Q("eq", Q("in", target_key(V("item")), V("newKeys")), C(False)))),
        ("baseline", measured(updated, old)),
        ("searched", {"op":"iterate", "stateName":"frontier", "indexName":"inverseTrial", "maximum":C(12),
            "initial":R(best=compact(old), bestScore=G(V("baseline"), "/score"), bestLoads=old_loads, gainIndex=C(0),
                history=C([]), closed=C(False), accepted=C(None)),
            "condition":Both(Q("eq", G(frontier, "/closed"), C(False)), Q("lt", G(frontier, "/gainIndex"), Len(ladder)),
                Q("gt", G(frontier, "/bestScore"), C(0.0))),
            "body":trial}),
        ("finalState", G(V("searched"), "/state")),
        ("bestResult", Require(Q("ne", G(V("finalState"), "/accepted"), C(None)), G(V("finalState"), "/accepted"),
            "unresolved-bounded-short-planar-inverse-correction-no-publication")),
    ], Merge(best, R(physicalCorrection=Merge(G(best, "/physicalCorrection"), R(inverseSearch=R(
        method=C("bounded-diagonal-residual-descent-with-full-native-replay"),
        objective=C("normalized-new-target-position-and-velocity-with-retained-goals-checked"),
        initialMeasuredScore=G(V("baseline"), "/score"), completedTrials=G(V("finalState"), "/history"),
        exactSignedExteriorObserved=C(True), nonlinearConvergenceGuaranteed=C(False),
        signedPriorLoadDigest=load_digest(old_loads)))))))
    return {
        "artwork.replay-physical-loads":{"parameters":["prepared","loads"],"body":L([
            ("plan", Call("artwork.dynamic-plan-with-loads", art, sampled, G(p, "/receiver"), V("loads"))),
            ("native", G(native_invocation(namespace, cycle_operation, G(V("plan"), "/cycleInput")), "/result")),
        ], Call("artwork.dynamic-realize", art, sampled, G(V("plan"), "/constraints"), V("native"),G(V("plan"),"/loads"),G(V("plan"),"/externalForceWindow",C(None)),
            G(V("plan"),"/cycleInput/steps/0/forceExpressions")))},
        "artwork.solve-short-physical-inverse":{"parameters":["prepared","signedBoundary","signedLoads","targets"],"body":body},
    }
