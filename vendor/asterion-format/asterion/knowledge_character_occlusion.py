"""Owned hypotheses for occluded Character landmarks.

A hypothesis carries acquired local coordinates for its target AND an
independent check landmark. It is exercised only against currently fitted
anchors, never substituted for visible measurements or canonical facts.
"""
from __future__ import annotations

from .knowledge_providers import (
    A, At, Both, C, Call, Filter, G, L, Len, Map, Merge, Q, R, T, V,
    fail, finite, keyed,
)


def prepare_completion(source, features, local_ids, evidence, budget):
    if not isinstance(source, dict) or source.get("schema") != "asterion.character-occlusion-completion/1":
        fail("invalid_character_completion", "Occlusion completion needs its acquired native hypothesis schema")
    rows = keyed(source["hypotheses"])
    if not rows:
        fail("invalid_character_completion", "No acquired occlusion hypotheses were supplied")
    result = []
    for identity, hypothesis in sorted(rows.items()):
        budget.charge(work=256, reserve=4096)
        names = [hypothesis["feature"], *hypothesis["anchors"], hypothesis["heldoutFeature"]]
        ids = [local_ids.get(name, name) for name in names]
        if len(ids) != 5 or len(set(ids)) != 5 or any(name not in features for name in ids):
            fail("unbound_character_completion", "A target, three anchor features and an independent check feature must be distinct and owned")
        pins = hypothesis["evidence"]
        if not isinstance(pins, list) or not pins or len(set(pins)) != len(pins) or not set(pins) <= evidence:
            fail("unscoped_character_completion", "Each occlusion hypothesis needs retained authorized evidence")
        if hypothesis.get("units") != "m" or not isinstance(hypothesis.get("frame"), str) or not hypothesis["frame"]:
            fail("unscoped_character_completion", "An occluded candidate needs an exact metric frame")
        coordinates = {}
        for role in ("targetLocal", "heldoutLocal"):
            point = hypothesis[role]
            if not isinstance(point, list) or len(point) != 3:
                fail("invalid_character_completion", "Actual local construction requires three coordinates")
            coordinates[role] = [finite(component) for component in point]
        policy = {key: finite(hypothesis[key]) for key in ("minAnchorExtentMetres", "maxAnchorExtentMetres",
            "minimumRelativeArea", "maximumAnchorResidualSigma", "maximumHeldoutErrorMetres", "priorUncertaintyMetres")}
        if not 0 < policy["minAnchorExtentMetres"] <= policy["maxAnchorExtentMetres"] or not 0 < policy["minimumRelativeArea"] <= 1:
            fail("invalid_character_completion", "Anchor scale and minimum noncollinearity must have positive bounded domains")
        if any(policy[key] <= 0 for key in ("maximumAnchorResidualSigma", "maximumHeldoutErrorMetres", "priorUncertaintyMetres")):
            fail("invalid_character_completion", "Observation limits and retained prior uncertainty must be positive")
        result.append({"id": identity, "feature": ids[0], "anchors": ids[1:4], "heldoutFeature": ids[4],
            "frame": hypothesis["frame"], "units": "m", "evidence": list(pins), **coordinates, **policy})
    return result


def completion_functions(functions, hypotheses):
    from .knowledge_character import native_mesh_functions
    functions.update(native_mesh_functions("completion.vector"))
    vector = lambda op, *args: Call("completion.vector."+op, *args)
    define = lambda name, parameters, body: functions.update({"completion."+name: {"parameters": parameters, "body": body}})
    criterion = Both(Q("eq", G(V("candidate"), "/feature"), V("name")),
        Q("eq", G(V("candidate"), "/state"), C("fitted")),
        Q("eq", G(V("candidate"), "/frame", C(None)), G(V("hypothesis"), "/frame")))
    define("anchor", ["name", "fitted", "hypothesis"], L([
        ("matches", Filter(V("fitted"), criterion, "candidate")),
    ], T(Q("eq", Len(V("matches")), C(1)), L([
        ("anchor", At(V("matches"), C(0))),
        ("rows", G(V("anchor"), "/residuals")),
        ("visible", Filter(G(V("anchor"), "/observations"), Q("eq", G(V("item"), "/visibility"), C("visible")))),
        ("metric", Filter(V("visible"), Q("eq", G(V("item"), "/worldUnits", C(None)), G(V("hypothesis"), "/units")))),
        ("admitted", Filter(V("rows"), Q("le", G(V("item"), "/normalized"), G(V("hypothesis"), "/maximumAnchorResidualSigma")))),
        ("unique", {"op":"unique","value":Map(V("admitted"), G(V("item"), "/evidence"))}),
    ], T(Both(Q("ge", Len(V("unique")), C(2)), Q("eq", Len(V("admitted")), Len(V("rows"))), Q("eq", Len(V("visible")), Len(V("metric")))), V("anchor"), C(None))), C(None))))

    position = Map(C([0,1,2]), A("add", At(V("origin"), V("axis")),
        A("mul", At(V("local"), C(0)), At(V("u"), V("axis"))),
        A("mul", At(V("local"), C(1)), At(V("v"), V("axis"))),
        A("mul", At(V("local"), C(2)), At(V("normal"), V("axis")), V("scale"))), "axis")
    define("position", ["local", "origin", "u", "v", "normal", "scale"], position)
    predicted = lambda field: Call("completion.position", G(V("hypothesis"), "/"+field),
        V("origin"), V("u"), V("v"), V("normal"), V("scale"))

    calibrated = L([
        ("normal", Map(V("cross"), A("div", V("item"), V("area")))),
        ("heldoutEstimate", predicted("heldoutLocal")),
        ("heldoutResidual", vector("norm", vector("sub", V("heldoutEstimate"), G(V("heldout"), "/position")))),
    ], T(Q("le", V("heldoutResidual"), G(V("hypothesis"), "/maximumHeldoutErrorMetres")),
        R(hypothesis=G(V("hypothesis"), "/id"), position=predicted("targetLocal"), units=G(V("hypothesis"), "/units"),
          frame=G(V("hypothesis"), "/frame"), epistemic=C("inferred-not-observed"),
          evidence=G(V("hypothesis"), "/evidence"), observedAnchorFits=V("anchors"),
          heldoutFit=V("heldout"), heldoutResidualMetres=V("heldoutResidual"),
          priorUncertaintyMetres=G(V("hypothesis"), "/priorUncertaintyMetres"), canonicalMutation=C(False)),
        C(None)))
    geometry = L([
        ("origin", G(At(V("anchors"), C(0)), "/position")),
        ("u", vector("sub", G(At(V("anchors"), C(1)), "/position"), V("origin"))),
        ("v", vector("sub", G(At(V("anchors"), C(2)), "/position"), V("origin"))),
        ("lengthU", vector("norm", V("u"))), ("lengthV", vector("norm", V("v"))),
        ("scale", A("mul", C(.5), A("add", V("lengthU"), V("lengthV")))),
        ("cross", vector("cross", V("u"), V("v"))), ("area", vector("norm", V("cross"))),
    ], T(Both(*[Both(Q("ge", V(length), G(V("hypothesis"), "/minAnchorExtentMetres")),
        Q("le", V(length), G(V("hypothesis"), "/maxAnchorExtentMetres"))) for length in ("lengthU","lengthV")],
        Q("ge", V("area"), A("mul", V("lengthU"), V("lengthV"), G(V("hypothesis"), "/minimumRelativeArea")))),
        calibrated, C(None)))
    define("evaluate", ["hypothesis", "fitted"], L([
        ("anchors", Map(G(V("hypothesis"), "/anchors"), Call("completion.anchor", V("item"), V("fitted"), V("hypothesis")))),
        ("heldout", Call("completion.anchor", G(V("hypothesis"), "/heldoutFeature"), V("fitted"), V("hypothesis"))),
    ], T(Both(Q("eq", Len(Filter(V("anchors"), Q("ne", V("item"), C(None)))), C(3)),
        Q("ne", V("heldout"), C(None))), geometry, C(None))))
    define("candidate", ["feature", "fitted"], L([
        ("observations", G(V("feature"), "/observations", C([]))),
        ("eligible", Both(Q("eq", G(V("feature"), "/state"), C("underdetermined")),
            Q("gt", Len(Filter(V("observations"), Q("eq", G(V("item"), "/visibility"), C("occluded")))), C(0)),
            Q("eq", Len(Filter(V("observations"), Q("in", G(V("item"), "/visibility"), C(["occluded","out-of-view"])))),
                Len(V("observations"))))),
        ("matches", Filter(C(hypotheses), Q("eq", G(V("item"), "/feature"), G(V("feature"), "/feature")))),
        ("evaluated", T(V("eligible"), Map(V("matches"), Call("completion.evaluate", V("item"), V("fitted"))), C([]))),
        ("supported", Filter(V("evaluated"), Q("ne", V("item"), C(None)))),
    ], T(Q("gt", Len(V("supported")), C(0)), Merge(V("feature"),
        R(state=T(Q("eq", Len(V("supported")), C(1)), C("inferred-occluded"), C("occluded-alternatives")),
          completionCandidates=V("supported"), canonicalMutation=C(False))), V("feature"))))
    return lambda fitted: Map(fitted, Call("completion.candidate", V("item"), fitted))
