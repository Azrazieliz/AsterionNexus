"""Finite scalar/vector Motion acquisition from independent original clocks.

Only an actually decoded non-rotation LINEAR animation channel contributes
between-key fit-knot support. Reopened STEP channels can independently check
an entire fitted interval including both sides of their authored jumps, but
never fill fit knots. The fitted law remains a candidate; independent
product acceptance is separate.
"""
from .knowledge_providers import A, At, Both, C, Call, Concat, Filter, Fold, L, Len, List, Map, Q, R, Range, T, V, Z
from .knowledge_motion import _rational
from .owned.knowledge_reconstruction_native import All, Flat, G, Max, Unique


def affine_call(name, *args):
    return Call("motion.finite.affine." + name, *args)


def delta(first, last):
    """Subtract the original rational clocks before numeric projection."""
    return _rational(last, offset=_rational(first, scale=C(-1)))


def elapsed(first, last):
    return _rational(delta(first, last), floating=True)


def affine_original_fit_functions(policy):
    functions = {}
    def define(name, parameters, body):
        functions["motion.finite.affine." + name] = {"parameters": parameters, "body": body}

    track, clock, segment = V("track"), V("clock"), V("segment")
    samples = G(track, "/samples")
    visible = lambda row: Call("motion.finite.visible", row)
    exact = lambda row: G(row, "/exactTime")
    sigma = lambda row: G(row, "/sigma")
    value = lambda row: G(row, "/value")
    max_gap = C(policy["maximumInterpolationGap"])
    start, end = G(segment, "/startClock"), G(segment, "/endClock")
    define("authored", ["track"], Both(
        Q("eq", G(track, "/representation", None), C("native-3d")),
        Q("eq", G(track, "/originalInterpolation", None), C("LINEAR")),
        Q("in", G(track, "/sourceChannelPath", None), C(["translation", "scale", "weights"])),
        Q("eq", G(track, "/extraction/kind", None), C("actual-original-native-animation-accessors")),
        Q("eq", G(track, "/extraction/sourceValuesRecomputed", False), C(True)),
        Q("eq", G(track, "/extraction/target/path", None), G(track, "/sourceChannelPath", None))))

    # Binary search over actual exact keys, not rounded absolute seconds.
    state, index = V("state"), V("i")
    define("first-at-or-after", ["track", "clock"], G({"op": "iterate",
        "initial": R(lo=C(0), hi=Len(samples)),
        "condition": Q("lt", G(state, "/lo"), G(state, "/hi")),
        "body": L([("mid", Z("add", G(state, "/lo"), Z("div", Z("sub", G(state, "/hi"), G(state, "/lo")), C(2))))],
                  T(Q("lt", exact(At(samples, V("mid"))), clock),
                    R(lo=Z("add", V("mid"), C(1)), hi=G(state, "/hi")),
                    R(lo=G(state, "/lo"), hi=V("mid")))),
        "stateName": "state", "maximum": C(policy["maximumObservations"].bit_length()+1)}, "/state/lo"))

    left, right = V("left"), V("right")
    dt = elapsed(exact(left), exact(right))
    admissible = Both(visible(left), visible(right), Q("lt", exact(left), exact(right)), Q("le", delta(exact(left), exact(right)), max_gap))
    define("cell-admissible", ["left", "right"], admissible)
    sample = At(samples, index)
    # The linear source curve's value is a constraint from the original
    # animation accessors, not a new independent measurement. The error
    # envelope never shrinks by treating adjacent samples as independent.
    u = V("fraction")
    point = Map(Range(C(0), Len(value(left))),
        A("add", A("mul", A("sub", C(1.), u), At(value(left), V("axis"))),
          A("mul", u, At(value(right), V("axis")))), "axis")
    bracket = L([("left", At(samples, Z("sub", index, C(1)))), ("right", sample)],
        T(Both(affine_call("authored", track), affine_call("cell-admissible", left, right),
               Q("lt", exact(left), clock), Q("lt", clock, exact(right))),
            L([("fraction", A("div", elapsed(exact(left), clock), dt))],
              R(kind=C("authored-linear-interval"), value=point,
                sigma=A("max", sigma(left), sigma(right)), exactTime=clock,
                sourceKeys=List(exact(left), exact(right)))), C(None)))
    define("support", ["track", "clock"], L([("i", affine_call("first-at-or-after", track, clock))],
        T(Q("lt", index, Len(samples)),
            T(Q("eq", exact(sample), clock),
                T(visible(sample), R(kind=C("exact-original"), value=value(sample), sigma=sigma(sample),
                    exactTime=clock, sourceKeys=List(clock)), C(None)),
                T(Q("gt", index, C(0)), bracket, C(None))), C(None))))

    # Every genuinely observed source knot remains available for checking.
    # A model need not add a knot at every raw curve key in a mixed cohort,
    # because the actual intervening piecewise-affine curve is checked below.
    fits = V("fits")
    raw = lambda row: affine_call("authored", row)
    ordinary = Filter(fits, Q("eq", raw(V("item")), C(False)))
    keys = lambda tracks: Flat(Map(tracks, Map(G(V("item"), "/samples"), exact(V("item")))))
    define("clocks", ["fits"], L([("ordinary", ordinary)],
        Unique(Concat(keys(T(Q("gt", Len(V("ordinary")), C(0)), V("ordinary"), fits)),
            Flat(Map(fits, Map(Filter(G(V("item"), "/samples"), Q("eq", visible(V("item")), C(False))), exact(V("item")))))))))

    def normalize(row):
        prediction = Call("motion.finite.point", segment, exact(row))
        return L([("prediction", prediction)], R(work=G(track, "/sourceWork"),
            time=_rational(exact(row), floating=True), exactTime=exact(row), kind=G(row, "/kind"),
            sourceKeys=G(row, "/sourceKeys"),
            maximumSourceNormalizedError=Fold(Range(C(0), Len(value(row))), C(0.),
                A("max", V("acc"), A("div", A("abs", A("sub", At(value(row), V("axis")), At(V("prediction"), V("axis")))), sigma(row))), "axis"),
            maximumNormalizedError=Fold(Range(C(0), Len(value(row))), C(0.),
                A("max", V("acc"), A("div", A("abs", A("sub", At(value(row), V("axis")), At(V("prediction"), V("axis")))),
                  A("max", sigma(row), G(segment, "/sigma")))), "axis")))
    first, last = V("first"), V("last")
    inner = Filter(samples, Both(Q("gt", exact(V("item")), start), Q("lt", exact(V("item")), end), visible(V("item"))))
    # Complete source curve coverage is distinct from merely observing one
    # point. Every crossed original cell must remain visible and within the
    # signed interpolation-gap policy. Affine differences attain their max
    # magnitude at the union of the original and candidate segment endpoints.
    cells = Filter(Range(C(1), Len(samples)), Both(
        Q("lt", exact(At(samples, Z("sub", V("item"), C(1)))), end),
        Q("gt", exact(At(samples, V("item"))), start)))
    complete = Both(Q("ne", first, C(None)), Q("ne", last, C(None)), Q("gt", Len(V("cells")), C(0)),
        All(V("cells"), affine_call("cell-admissible", At(samples, Z("sub", V("item"), C(1))), At(samples, V("item")))))
    inner_originals = Map(inner, R(kind=C("exact-original"), value=value(V("item")), sigma=sigma(V("item")),
        exactTime=exact(V("item")), sourceKeys=List(exact(V("item")))))
    all_checks = Map(Concat(Filter(List(first, last), Q("ne", V("item"), C(None))), inner_originals), normalize(V("item")))
    define("span", ["track", "segment"], L([
        ("first", affine_call("support", track, start)), ("last", affine_call("support", track, end)),
        ("cells", cells)], R(work=G(track, "/sourceWork"), scope=C("complete-authored-linear-source-curve"), complete=complete, checks=all_checks)))
    # A STEP accessor is a hold followed by a jump, not a linear transport.
    # It can independently check an affine candidate. It cannot provide a
    # fitted observation between source keys or establish derivative parity.
    define("authored-step", ["track"], Both(
        Q("eq", G(track, "/representation", None), C("native-3d")),
        Q("eq", G(track, "/originalInterpolation", None), C("STEP")),
        Q("in", G(track, "/sourceChannelPath", None), C(["translation", "scale", "weights"])),
        Q("eq", G(track, "/extraction/kind", None), C("actual-original-native-animation-accessors")),
        Q("eq", G(track, "/extraction/sourceValuesRecomputed", False), C(True)),
        Q("eq", G(track, "/extraction/target/path", None), G(track, "/sourceChannelPath", None))))
    cell = V("sourceCell")
    clip_start = T(Q("gt", exact(left), start), exact(left), start)
    clip_end = T(Q("lt", exact(right), end), exact(right), end)
    def step_row(time, observed, kind):
        return R(kind=C(kind), value=value(observed), sigma=sigma(observed),
            exactTime=time, sourceKeys=List(exact(left), exact(right)))
    # On a held source cell the candidate difference is affine, so the two
    # limiting comparisons bound the entire open cell. At a covered right
    # key independently check the actual post-jump value at that same clock.
    step_cell = L([
        ("left", At(samples, Z("sub", cell, C(1)))), ("right", At(samples, cell)),
        ("lo", clip_start), ("hi", clip_end),
    ], T(affine_call("cell-admissible", left, right),
        Concat(List(step_row(V("lo"), left, "authored-step-hold-first"),
                    step_row(V("hi"), left, "authored-step-hold-limit")),
               T(Q("eq", V("hi"), exact(right)),
                    List(step_row(V("hi"), right, "authored-step-post-jump")), C([]))),
        C([])))
    start_key, end_key = At(samples, C(0)), At(samples, Z("sub", Len(samples), C(1)))
    define("step-span", ["track", "segment"], L([
        ("sourceCells", Map(cells, step_cell, "sourceCell")),
        ("sourceRows", Flat(V("sourceCells"))),
    ], R(work=G(track, "/sourceWork"), scope=C("complete-authored-step-source-curve"),
        complete=Both(Q("ge", start, exact(start_key)), Q("le", end, exact(end_key)),
            Q("gt", Len(V("sourceCells")), C(0)), All(V("sourceCells"), Q("gt", Len(V("item")), C(0)))),
        checks=Map(V("sourceRows"), normalize(V("item"))))))
    define("authored-cubic", ["track"], Both(
        Q("eq", G(track, "/representation", None), C("native-3d")),
        Q("eq", G(track, "/originalInterpolation", None), C("CUBICSPLINE")),
        Q("in", G(track, "/sourceChannelPath", None), C(["translation", "scale", "weights"])),
        Q("eq", G(track, "/extraction/kind", None), C("actual-original-native-animation-accessors")),
        Q("eq", G(track, "/extraction/sourceValuesRecomputed", False), C(True)),
        Q("eq", G(track, "/extraction/target/path", None), G(track, "/sourceChannelPath", None))))
    lo, hi = V("lo"), V("hi")
    source_width = Len(value(left))
    complete_tangents = Both(Q("eq", Len(G(left, "/outgoing", C([]))), source_width),
        Q("eq", Len(G(right, "/incoming", C([]))), source_width), Q("eq", Len(value(right)), source_width))
    original_cubic_check = L([("lo", clip_start), ("hi", clip_end),
        ("bounds", {"op":"numeric.bound-motion-curve", "request":R(
            sourceFirst=value(left), sourceLast=value(right), sourceOutgoing=G(left,"/outgoing"), sourceIncoming=G(right,"/incoming"),
            candidateFirst=G(segment,"/first"), candidateLast=G(segment,"/last"),
            sourceDuration=delta(exact(left),exact(right)), candidateDuration=delta(start,end),
            sourceOffset=delta(exact(left),lo), candidateOffset=delta(start,lo), window=delta(lo,hi),
            sourceSigma=A("max",sigma(left),sigma(right)), candidateSigma=G(segment,"/sigma"))})],
        R(work=G(track,"/sourceWork"),time=_rational(lo,floating=True),exactTime=lo,
            kind=C("authored-cubic-Hermite-interval"),sourceKeys=List(exact(left),exact(right)),interval=List(lo,hi),
            maximumSourceNormalizedError=G(V("bounds"),"/maximumSourceNormalizedError"),
            maximumNormalizedError=G(V("bounds"),"/maximumNormalizedError")))
    cubic_cell = L([
        ("left", At(samples, Z("sub", cell, C(1)))), ("right", At(samples, cell)),
    ], T(Both(affine_call("cell-admissible", left, right),complete_tangents),original_cubic_check,C(None)))
    define("cubic-span", ["track", "segment"], L([
        ("sourceCells", Map(cells,cubic_cell,"sourceCell")),
        ("checks", Filter(V("sourceCells"),Q("ne",V("item"),C(None)))),
    ], R(work=G(track,"/sourceWork"),scope=C("complete-authored-cubic-Hermite-source-curve"),
        complete=Both(Q("ge",start,exact(start_key)),Q("le",end,exact(end_key)),
            Q("gt",Len(V("checks")),C(0)),Q("eq",Len(V("checks")),Len(V("sourceCells")))),
        checks=V("checks"))))
    return functions
