"""Exact cyclic phase input and independent continuous E04 coordinate observer.

Neither operation is a learned temporal generator. The phase tensor is an
input to one, and the observer checks its actual retained native curve, not
exported frames or a claim that the first and last image look alike.
"""
from __future__ import annotations

from math import tau

from ..knowledge_providers import A, At, Both, C, Call, Concat, Filter, Fold, G, I, L, Len, List, Map, Program, Q, R, Range, Require, T, V, Z
from .contracts import OwnedFault


_LIMITS = ("maximumPeriodFrames", "maximumWindowSamples", "maximumHarmonics", "maximumCoordinates", "maximumCells")
_ZERO = C({"numerator": 0, "denominator": 1})
_NEG_ONE = C({"numerator": -1, "denominator": 1})
FEATURE_OUTPUTS = ("schema", "phase", "frameResidues", "channelOrder", "periodFrames", "strideFrames",
    "operatorEvidenceAcquired", "productionRepeatAuthorized")
SEAM_OUTPUTS = ("schema", "state", "distinctEndpointCells", "period", "startJet", "terminalJet", "seam",
    "interiorJoins", "exactInteriorC1", "nonconstant", "curveDigest", "signedSourceAuthorityVerified",
    "rasterBindingProved", "productionRepeatAuthorized")
WINDOW_OUTPUTS = ("schema", "state", "phase", "sourceLatent", "latent", "media", "liftPin", "calibrationPin",
    "nativeModelRevision", "fitScope", "operatorEvidenceAcquired", "rasterBindingProved", "productionRepeatAuthorized")
PHASE_CLOCK_CONVENTION = "codec-cell-start-on-retained-original-packet-lattice"
PHASE_SOURCE_PROJECTION = "temporal-owned-codec-encode-spatial-channel-mean"
PHASE_TRANSITION_EVIDENCE = "asterion.native-decoded-changing-frame-pairs/1"


def phase_transition_keys(rows, pointer):
    return Fold(Map(rows, {"op":"unique","value":G(V("item"),pointer)}), C([]), Concat(V("acc"),V("item")))


def phase_fit_scope(plan):
    """Signed numerical gauge shared by actual acquisition and consumption."""
    return {
        "schema": "asterion.planar-phase-lift-fit-scope/1",
        "sourceShape": [1, plan["phase_input_channels"], *plan["extent"]],
        "latentShape": list(plan["latent_shape"]),
        "strideFrames": plan["codec_factor"],
        "featureClock": PHASE_CLOCK_CONVENTION,
        "sourceProjection": PHASE_SOURCE_PROJECTION,
    }


def phase_policy(raw):
    if not isinstance(raw, dict) or set(raw) != {"schema", *_LIMITS} or raw["schema"] != "asterion.planar-phase-policy/1":
        raise OwnedFault("invalid_planar_phase_policy", "Exact cyclic phase and continuous witness extents must be enrolled")
    if any(type(raw[key]) is not int or not 1 <= raw[key] < 2**31 for key in _LIMITS):
        raise OwnedFault("invalid_planar_phase_policy", "Finite native period, temporal cells, and witness extents are required")
    if raw["maximumPeriodFrames"] < 3 or raw["maximumCells"] < 2:
        raise OwnedFault("invalid_planar_phase_policy", "A non-aliased phase cycle and distinct inward cells are required")
    return dict(raw)


def phase_enrollment(raw, actual):
    if not isinstance(raw, dict) or set(raw) != {"schema", "revision", "evidence", "policy"} or raw["schema"] != "asterion.planar-phase-enrollment/1":
        raise OwnedFault("unacquired_planar_phase_enrollment", "An actual executable-owned phase instrument enrollment is required")
    roots = raw["evidence"]
    if not isinstance(roots, list) or not roots or any(not isinstance(root, str) or root not in actual for root in roots) or len(roots) != len(set(roots)):
        raise OwnedFault("unacquired_planar_phase_enrollment", "The phase instrument needs exact authorized evidence roots")
    if not isinstance(raw["revision"],str) or not raw["revision"] or raw["revision"]=="self":
        raise OwnedFault("unacquired_planar_phase_enrollment", "The phase instrument needs an exact signed enrollment revision")
    return {"revision": raw["revision"], "evidence": list(roots), "policy": phase_policy(raw["policy"])}


def phase_lift_enrollment(raw, phase, actual):
    fields={"schema","lift","calibration","fittingEvidence","checkingEvidence","harmonics","baseModelRevision","maximumSourceMagnitude"}
    if not isinstance(raw,dict) or set(raw)!=fields or raw["schema"]!="asterion.planar-phase-lift-enrollment/1":
        raise OwnedFault("unacquired_planar_phase_lift","The actual fitted phase-to-latent operator and independent check must be separately pinned")
    for role in ("lift","calibration"):
        pin=raw[role]
        if not isinstance(pin,dict) or set(pin)!={"namespace","revision","object"} or any(
                not isinstance(value,str) or not 1<=len(value)<=512 for value in pin.values()) or pin["revision"]=="self":
            raise OwnedFault("unacquired_planar_phase_lift","An exact signed phase lift or check locator is missing",role=role)
    if raw["lift"]["namespace"]==raw["calibration"]["namespace"]:
        raise OwnedFault("unacquired_planar_phase_lift","The held-out adjudicator must be independently owned")
    for role in ("fittingEvidence","checkingEvidence"):
        roots=raw[role]
        if not isinstance(roots,list) or not roots or any(not isinstance(root,str) or root not in actual for root in roots) or len(roots)!=len(set(roots)):
            raise OwnedFault("unacquired_planar_phase_lift","The phase lift needs complete authorized fitting/checking evidence",role=role)
    if set(raw["fittingEvidence"])&set(raw["checkingEvidence"]):
        raise OwnedFault("unacquired_planar_phase_lift","Phase fitting and held-out evidence cannot be reused in both partitions")
    revision=raw["baseModelRevision"]
    if not isinstance(revision,str) or len(revision)!=64 or any(symbol not in "0123456789abcdef" for symbol in revision):
        raise OwnedFault("unacquired_planar_phase_lift","Phase acquisition must name the actual base-model revision")
    harmonics=raw["harmonics"]
    magnitude=raw["maximumSourceMagnitude"]
    if type(harmonics) is not int or not 1<=harmonics<=phase["policy"]["maximumHarmonics"] or type(magnitude) not in (int,float) or not 0<magnitude<=float.fromhex("0x1.fffffep+127"):
        raise OwnedFault("invalid_planar_phase_lift","Bounded, f32-representable harmonic latent conditioning is required")
    return {**raw}


def _rational(value, *, scale=None, offset=None):
    result = {"op": "rational", "value": value}
    if scale is not None:
        result["scale"] = scale
    if offset is not None:
        result["offset"] = offset
    return result


def _difference(later, earlier):
    return _rational(later, offset=_rational(earlier, scale=_NEG_ONE))


def _array(value):
    return G({"op": "match", "value": value, "pattern": {"$var": "item", "$type": "array"}}, "/matched")


def _object(value):
    return G({"op": "match", "value": value, "pattern": {"$var": "item", "$type": "object"}}, "/matched")


def _string(value):
    return G({"op": "match", "value": value, "pattern": {"$var": "item", "$type": "string"}}, "/matched")


def _all(items, expression, name="item"):
    return Q("eq", Len(Filter(items, expression, name)), Len(items))


def _id(value):
    return T(_string(value), Both(Q("gt", Len(value), C(0)), Q("le", Len(value), C(512))), C(False))


def compile_phase_features(raw_policy, *, maximum_subframe_denominator=None):
    """Produce harmonic phase features in exact chronological cyclic order.

    Frame residues are reduced as integers before trig. The exact same phase
    sample has the same numerical representation even across signed resets
    or when observed in a different overlapping window.
    """
    policy = phase_policy(raw_policy)
    fractional=maximum_subframe_denominator is not None
    period, stride, count, base, harmonics = map(V, ("period", "stride", "count", "base", "harmonics"))
    frame = Z("rem", Z("add", base, Z("mul", stride, V("sample"))), period)
    den=V("fractionDenominator")
    num=V("fractionNumerator")
    if fractional:
        # Integer residues precede every floating coordinate. The admitted
        # product cap prevents signed integer overflow even at maximum order.
        if type(maximum_subframe_denominator) is not int or maximum_subframe_denominator<2 or (
            maximum_subframe_denominator*policy["maximumPeriodFrames"]*policy["maximumHarmonics"]>=2**63):
            raise OwnedFault("invalid_planar_subframe_clock", "Bounded exact rational phase products must fit the native integer clock")
        mod=Z("mul",period,den)
        shifted=Z("rem",Z("add",Z("mul",frame,den),num),mod)
        angle=A("mul",C(tau),A("div",Z("rem",Z("mul",V("order"),shifted),mod),mod))
    else:
        angle = A("mul", C(tau), A("div", Z("rem", Z("mul", V("order"), frame), period), period))
    pairs = Map(Range(C(1), Z("add", harmonics, C(1))), L([
        ("rows", Map(Range(C(0), count), L([("angle", angle)],
            R(cos=A("cos", V("angle")), sin=A("sin", V("angle")))), "sample")),
    ], List(Map(V("rows"), G(V("item"), "/cos")), Map(V("rows"), G(V("item"), "/sin")))), "order")
    flatten = lambda values: Fold(values, C([]), {"op": "concat", "args": [V("acc"), V("item")]})
    contents = L([
        ("period", I("/periodFrames")), ("stride", I("/strideFrames")), ("count", I("/sampleCount")),
        ("harmonics", I("/harmonics")),
        *([("suppliedDenominator",I("/offset/denominator")),("suppliedNumerator",I("/offset/numerator")),
            ("fractionAdmission",Require(Both(Q("gt",V("suppliedDenominator"),C(0)),Q("le",V("suppliedDenominator"),C(maximum_subframe_denominator)),
                Q("ge",V("suppliedNumerator"),C(0)),Q("le",V("suppliedNumerator"),V("suppliedDenominator"))),C(True),
                "bounded-exact-one-frame-shift")),
            ("exactOffset",_rational(I("/offset"))),("fractionDenominator",G(V("exactOffset"),"/denominator")),
            ("fractionNumerator",G(V("exactOffset"),"/numerator"))] if fractional else []),
        ("admission", Require(Both(Q("ge", period, C(3)), Q("le", period, C(policy["maximumPeriodFrames"])),
            Q("gt", stride, C(0)), Q("lt", stride, period), Q("gt", count, C(0)),
            Q("le", count, C(policy["maximumWindowSamples"])), Q("gt", harmonics, C(0)),
            Q("le", harmonics, C(policy["maximumHarmonics"])),
            Q("eq", Z("rem", period, stride), C(0)),
            Q("lt", Z("mul", C(2), harmonics), Z("div", period, stride))), C(True),
            "exact-cyclic-phase-lattice-and-nonaliased-harmonic-admission")),
        ("offset", Z("rem", I("/originFrame"), period)),
        ("base", T(Q("lt", V("offset"), C(0)), Z("add", V("offset"), period), V("offset"))),
        ("phaseChannels", flatten(pairs)),
    ], R(schema=C("asterion.planar-cyclic-phase-features/1"),
        phase=R(shape=List(C(1), Z("mul", C(2), harmonics), count), values=flatten(V("phaseChannels"))),
        frameResidues=Map(Range(C(0), count), frame, "sample"),
        channelOrder=C("cos-then-sin-for-each-increasing-harmonic"), periodFrames=period, strideFrames=stride,
        operatorEvidenceAcquired=C(False), productionRepeatAuthorized=C(False),
        **({"offset":R(numerator=num,denominator=den)} if fractional else {})))
    return Program(contents)


def compile_continuous_seam_observer(raw_policy, *, enrolled=None):
    """Compute actual value/velocity jets from both adjacent cubic polynomials.

    Controls and clocks are explicitly exact rational values. The native
    rational kernel rejects unrepresentable or unreduced inputs; no float
    tolerance or finite difference of presentation samples enters equality.
    """
    policy = phase_policy(raw_policy)
    functions = {}
    def define(name, params, body):
        functions["planarPhase." + name] = {"parameters": params, "body": body}
    def call(name, *args):
        return Call("planarPhase." + name, *args)
    source, width, row = V("source"), V("width"), V("row")
    segment = V("segment")
    duration = V("duration")
    reciprocal = _rational(R(numerator=G(duration, "/denominator"), denominator=G(duration, "/numerator")))
    derivative = lambda a, z: _rational(_difference(At(row, C(z)), At(row, C(a))),
        scale=_rational(reciprocal, scale=C(3)))
    define("read-cell", ["segment", "width"], L([
        ("duration", _difference(G(segment, "/end"), G(segment, "/start"))),
        ("controls", G(segment, "/controls")),
        ("admission", Require(Both(_id(G(segment, "/id")), Q("gt", duration, _ZERO), _array(V("controls")),
            Q("eq", Len(V("controls")), width),
            _all(V("controls"), Both(_array(row), Q("eq", Len(row), C(4)), _all(row, _object(V("exact")), "exact")), "row")),
            C(True), "exact-positive-phase-cell-with-complete-rational-bernstein-controls")),
        ("rows", Map(V("controls"), Map(row, _rational(V("item"))), "row")),
    ], R(id=G(segment, "/id"), start=G(segment, "/start"), end=G(segment, "/end"),
        startJet=R(value=Map(V("rows"), At(row, C(0)), "row"), velocity=Map(V("rows"), derivative(0, 1), "row")),
        endJet=R(value=Map(V("rows"), At(row, C(3)), "row"), velocity=Map(V("rows"), derivative(2, 3), "row")),
        nonconstant=Q("gt", Len(Filter(V("rows"), Q("gt", Len({"op": "unique", "value": row}), C(1)), "row")), C(0)),
        controlsDigest={"op": "digest", "domain": "owned-planar-phase-bernstein-controls/v1", "value": V("rows")})))
    cells = V("cells")
    first, terminal = V("first"), V("terminal")
    define("compare-jet", ["left", "right"], R(positionExact=Q("eq", G(V("left"), "/value"), G(V("right"), "/value")),
        velocityExact=Q("eq", G(V("left"), "/velocity"), G(V("right"), "/velocity"))))
    if enrolled is None:
        source_bindings = [("source", I("/trajectory"))]
        evidence = {}
    else:
        from .production_native import scoped_request
        handle, reply, witness = V("sourceHandle"), V("sourceReply"), V("sourceRow")
        pointer = C("/payload/planarContinuousPhaseTrajectory")
        source_bindings = [
            ("sourceHandle", I("/source")),
            ("pin", Require(Both(_id(G(handle, "/namespace")), _id(G(handle, "/revision")),
                Q("ne", G(handle, "/revision"), C("self")), _id(G(handle, "/object"))),
                R(namespace=G(handle, "/namespace"), revision=G(handle, "/revision"), object=G(handle, "/object")),
                "exact-signed-planar-phase-trajectory-locator")),
            ("sourceReply", {"op": "native.query", "request": scoped_request(handle, operation=C("get"), kind=C("objects"),
                id=G(handle, "/object"), pointer=pointer, limit=C(1))}),
            ("sourceRow", At(Require(Both(G(reply, "/complete"), Q("eq", Len(G(reply, "/records")), C(1)),
                Q("eq", G(reply, "/namespace"), G(handle, "/namespace")), Q("eq", G(reply, "/revision"), G(handle, "/revision"))),
                G(reply, "/records"), "exact-native-phase-authority-query"), C(0))),
            ("source", Require(Both(G(witness, "/present"), Q("eq", G(witness, "/id"), G(handle, "/object")),
                Q("eq", G(witness, "/pointer"), pointer)), G(witness, "/value"), "actual-retained-continuous-native-trajectory")),
        ]
        evidence = {"sourcePin": V("pin"), "instrumentEnrollment": C(enrolled)}
    body = L([
        *source_bindings,
        ("axis", G(source, "/coordinates")), ("segments", G(source, "/segments")),
        ("period", _rational(G(source, "/period"))),
        ("input", Require(Both(Q("eq", G(source, "/schema"), C("asterion.planar-continuous-phase-trajectory/1")),
            Q("eq", G(source, "/clockUnit"), C("s")), _object(G(source, "/period")), Q("gt", V("period"), _ZERO),
            _array(V("axis")), Q("gt", Len(V("axis")), C(0)), Q("le", Len(V("axis")), C(policy["maximumCoordinates"])),
            _all(V("axis"), _id(V("item"))), Q("eq", Len(V("axis")), Len({"op": "unique", "value": V("axis")})),
            _array(V("segments")), Q("ge", Len(V("segments")), C(2)), Q("le", Len(V("segments")), C(policy["maximumCells"])),
            _all(V("segments"), Both(_object(G(V("item"), "/start")), _object(G(V("item"), "/end"))))),
            C(True), "complete-present-exact-native-phase-trajectory")),
        ("cells", Map(V("segments"), call("read-cell", V("item"), Len(V("axis"))))),
        ("first", At(cells, C(0))), ("terminal", At(cells, Z("sub", Len(cells), C(1)))),
        ("joins", Map(Range(C(1), Len(cells)), L([
            ("leftCell", At(cells, Z("sub", V("i"), C(1)))), ("rightCell", At(cells, V("i"))),
        ], R(timeExact=Q("eq", G(V("leftCell"), "/end"), G(V("rightCell"), "/start")),
            interior=call("compare-jet", G(V("leftCell"), "/endJet"), G(V("rightCell"), "/startJet")))), "i")),
        ("coverage", Require(Both(Q("eq", G(first, "/start"), _ZERO), Q("eq", G(terminal, "/end"), V("period")),
            _all(V("joins"), G(V("item"), "/timeExact")),
            Q("eq", Len(cells), Len({"op": "unique", "value": Map(cells, G(V("item"), "/id"))}))),
            C(True), "distinct-native-cells-cover-the-complete-actual-period")),
        ("interiorExact", _all(V("joins"), Both(G(V("item"), "/interior/positionExact"),
            G(V("item"), "/interior/velocityExact")))),
        ("seam", call("compare-jet", G(terminal, "/endJet"), G(first, "/startJet"))),
        ("moving", Q("gt", Len(Filter(cells, G(V("item"), "/nonconstant"))), C(0))),
    ], R(schema=C("asterion.planar-continuous-phase-observation/1"),
        state=T(Both(V("moving"), V("interiorExact"), G(V("seam"), "/positionExact"), G(V("seam"), "/velocityExact")),
            C("exact-moving-coordinate-C1-cycle"), C("not-qualified-as-moving-C1-cycle")),
        distinctEndpointCells=List(G(first, "/id"), G(terminal, "/id")), period=V("period"),
        startJet=G(first, "/startJet"), terminalJet=G(terminal, "/endJet"),
        seam=V("seam"), interiorJoins=V("joins"), exactInteriorC1=V("interiorExact"), nonconstant=V("moving"),
        curveDigest={"op": "digest", "domain": "owned-planar-phase-continuous-trajectory/v1", "value": source},
        signedSourceAuthorityVerified=C(enrolled is not None), rasterBindingProved=C(False),
        productionRepeatAuthorized=C(False), **evidence))
    return Program(body, functions)


def phase_execution_functions(namespace, plan, entries, *, harmonics, maximum_source, require_variation=True):
    """The actual shared source projection, seed, context, learned flow and codec.

    The adjudicator may substitute a phase clock only at the source tensor
    port. Noise, typed context and the trained field/codec stay identical.
    """
    from .construction_native import native_functions
    from .production_native import native_invocation
    functions=native_functions(namespace,plan,entries)
    _,channels,times,height,width=plan["latent_shape"]
    stride=plan["codec_factor"]
    shape=C([1,channels,times,height,width])
    area=height*width
    idx=V("idx")
    sample_index=V("sampleIndex")
    phase=V("phase")
    lift=V("lift")
    def put(name,args,body):
        functions["planarShared."+name]={"parameters":args,"body":body}
    def invoke(key,**inputs):
        return G(native_invocation(namespace,entries[key],R(**inputs)),"/result")
    put("phase",["period","origin"],invoke("phase_input",periodFrames=V("period"),originFrame=Require(
        Q("eq",Z("rem",V("origin"),C(stride)),C(0)),V("origin"),"exact-native-phase-window-clock-origin"),
        strideFrames=C(stride),sampleCount=C(times),harmonics=C(harmonics)))
    scalar=At(G(phase,"/phase/values"),Z("add",Z("mul",idx,C(times)),V("time")))
    multiplier=At(At(G(lift,"/coefficients"),V("channel")),idx)
    lifted=Map(Range(C(0),C(channels)),Map(Range(C(0),C(times)),
        Fold(Range(C(0),C(2*harmonics)),At(G(lift,"/bias"),V("channel")),
            A("add",V("acc"),A("mul",multiplier,scalar)),"idx"),"time"),"channel")
    projected=At(At(V("lifted"),Z("div",sample_index,C(times*area))),Z("rem",Z("div",sample_index,C(area)),C(times)))
    put("source",["lift","phase"],L([
        ("lifted",lifted),
        *([("variation",Require(Q("gt",Len(Filter(V("lifted"),Q("gt",Len({"op":"unique","value":V("item")}),C(1)))),C(0)),
            C(True),"actual-phase-lift-must-vary-over-the-owned-latent-clock"))] if require_variation else []),
    ],R(shape=shape,values=Map(Range(C(0),C(channels*times*area)),L([("projected",projected)],
        Require(Q("le",A("abs",V("projected")),C(maximum_source)),V("projected"),
            "actual-phase-conditioned-source-latent-within-enrolled-extent")),"sampleIndex"))))
    noise_input=Map(G(phase,"/frameResidues"),{"op":"random",
        "seed":R(seed=V("seed"),period=G(phase,"/periodFrames"),residue=V("residue")),
        "stream":"owned-e04-phase-latent-noise/1","distribution":"normal","shape":C([1,channels,1,height,width])},"residue")
    noise=L([("time",Z("rem",Z("div",sample_index,C(area)),C(times)))],
        At(G(At(V("noiseSlices"),V("time")),"/values"),
            Z("add",Z("mul",Z("div",sample_index,C(times*area)),C(area)),Z("rem",sample_index,C(area)))))
    put("noise",["seed","phase"],L([("noiseSlices",noise_input)],
        R(shape=shape,values=Map(Range(C(0),C(channels*times*area)),noise,"sampleIndex"))))
    put("context",["instruction","construction"],L([("text",invoke("context",text=V("instruction")))],
        Call("construction.context",V("construction"),G(V("text"),"/context"),G(V("text"),"/mask"))))
    put("render",["noise","source","context"],L([
        ("latent",G(invoke("flow_source",state=V("noise"),source=V("source"),time=C({"shape":[1],"values":[0.]}),
            native=G(V("context"),"/context"),native_mask=G(V("context"),"/mask")),"/outputs/state")),
        ("media",G(invoke("codec",latent=V("latent")),"/outputs/media")),
    ],R(latent=V("latent"),media=V("media"))))
    return functions


def compile_phase_conditioned_window(namespace, plan, operations, *, single_frame=False):
    """Run the actual existing learned field on a separately acquired phase lift.

    The owned source port really consumes the new tensor. It is not a tag in
    the instruction or an image copied into every latent time cell. Only a
    fitted/checked lift for this exact learned model is admitted, and the
    result stays a window candidate, never a published or repeating clip.
    """
    from .production_native import native_invocation, scoped_request
    enrollment = plan["phase_lift"]
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    needed={"context","flow_source","codec","phase_input","construction_labels","construction_fields"}
    if single_frame:
        needed|={"phase_fractional_input","phase_frame"}
    if not needed<=entries.keys():
        raise OwnedFault("incomplete_plan","Phase conditioning needs the actual enrolled field, codec and native context")
    _,channels,times,_,_=plan["latent_shape"]
    if times<2:
        raise OwnedFault("invalid_planar_phase_lift","The acquired temporal field needs multiple actual latent time cells")
    harmonics=enrollment["harmonics"]
    phase_channels=2*harmonics
    functions=phase_execution_functions(namespace,plan,entries,harmonics=harmonics,maximum_source=enrollment["maximumSourceMagnitude"])
    if single_frame:
        from .animation_phase_subframe_native import fractional_sample_functions
        functions.update(fractional_sample_functions(namespace,plan,entries))
    lift, calibration, phase = map(V,("lift","calibration","phase"))
    lift_pin=C(enrollment["lift"])
    calibration_pin=C(enrollment["calibration"])
    basis_name=C("cos-then-sin-for-each-increasing-harmonic")
    def query(handle,kind,pointer):
        return {"op":"native.query","request":scoped_request(handle,operation=C("get"),kind=kind,
            id=G(handle,"/object"),pointer=pointer,limit=C(1))}
    def define(name,parameters,body):
        functions["planarLift."+name]={"parameters":parameters,"body":body}
    def call(name,*args):
        return Call("planarLift."+name,*args)
    handle, pointer, reply, witness = map(V,("handle","pointer","reply","witness"))
    # A stable signed pin names source and assertion, and the current router
    # separately enforces the actual live query grant for each clip.
    define("read-exact",["handle","table","pointer"],L([
        ("reply",query(handle,V("table"),pointer)),
        ("witness",At(Require(Both(G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1)),
            Q("eq",G(reply,"/namespace"),G(handle,"/namespace")),
            T(Q("eq",G(handle,"/revision"),C("self")),Q("ne",G(reply,"/revision"),C("self")),
                Q("eq",G(reply,"/revision"),G(handle,"/revision")))),G(reply,"/records"),"actual-exact-native-phase-authority"),C(0))),
    ],Require(Both(G(witness,"/present"),Q("eq",G(witness,"/id"),G(handle,"/object")),Q("eq",G(witness,"/pointer"),pointer)),
        G(witness,"/value"),"actual-retained-phase-authority-record")))
    number=lambda value:G({"op":"match","value":value,"pattern":{"$var":"scalar","$type":"number"}},"/matched")
    weights=G(lift,"/coefficients")
    bias=G(lift,"/bias")
    heldout=G(calibration,"/checks")
    evidence_rows=C(enrollment["checkingEvidence"])
    actual_base=V("baseRevision")
    signed_draft=G(calibration,"/rasterProductionReport",C(None))
    raster_comparison=C("true-vs-fixed-shuffled-phase-conditioned-independently-reopened-rgba8")
    fit_transitions=G(lift,"/fitExposure/exactChangingNonuniformFramePairs",C(None))
    heldout_transitions=phase_transition_keys(heldout,"/originalPacketClock/exactChangingNonuniformFramePairs")
    all_transitions=Concat(fit_transitions,heldout_transitions)
    independently_accepted_raster=Both(
        Q("eq",G(calibration,"/comparison"),raster_comparison),
        Q("eq",G(calibration,"/acceptedByIndependentAuthority",C(False)),C(True)),
        Q("eq",G(calibration,"/reportDigest",C(None)),
            {"op":"digest","domain":"owned-E04-independent-raster-production-adjudication/v1","value":signed_draft}),
        Q("eq",G(signed_draft,"/schema",C(None)),C("asterion.planar-phase-production-adjudication-draft/1")),
        Q("eq",G(signed_draft,"/comparison",C(None)),raster_comparison),
        Q("eq",G(signed_draft,"/state",C(None)),C("all-paired-production-checks-observed")),
        Q("eq",G(signed_draft,"/liftPin",C(None)),lift_pin),Q("eq",G(signed_draft,"/liftDigest",C(None)),V("liftDigest")),
        Q("eq",G(signed_draft,"/baseModelRevision",C(None)),actual_base),
        Q("eq",G(signed_draft,"/assignment/namespace",C(None)),G(calibration_pin,"/namespace")),
        Q("eq",G(signed_draft,"/assignment/object",C(None)),G(calibration_pin,"/object")),
        Q("eq",G(signed_draft,"/fitScope",C(None)),C(phase_fit_scope(plan))),
        Q("eq",G(lift,"/fitExposure/transitionFingerprintSchema",C(None)),C(PHASE_TRANSITION_EVIDENCE)),
        _array(fit_transitions),_all(heldout,_array(G(V("item"),"/originalPacketClock/exactChangingNonuniformFramePairs",C(None)))),
        Q("eq",Len(all_transitions),Len({"op":"unique","value":all_transitions})),
        Q("eq",G(signed_draft,"/transitionIndependence/schema",C(None)),C(PHASE_TRANSITION_EVIDENCE)),
        Q("eq",G(signed_draft,"/transitionIndependence/comparedUniquePairs",C(None)),Len(all_transitions)),
        Q("eq",G(signed_draft,"/transitionIndependence/duplicateFound",C(None)),C(False)),
        Q("eq",G(signed_draft,"/independentlyAssigned",C(None)),C(True)),
        Q("eq",G(signed_draft,"/signedProductionAdjudication",C(None)),C(False)),
        Q("eq",G(signed_draft,"/automaticEnrollment",C(None)),C(False)),
        Q("eq",G(signed_draft,"/productionRepeatAuthorized",C(None)),C(False)),
        Q("eq",G(signed_draft,"/checks",C(None)),heldout),
        _all(heldout,Both(Q("eq",G(V("item"),"/admitted",C(False)),C(True)),
            Q("eq",G(V("item"),"/observation/passed",C(False)),C(True)),
            Q("gt",G(V("item"),"/observation/framesIndependentlyReopenedPerArm",C(0)),C(1)),
            Q("ne",G(V("item"),"/observation/conditionedRasterDigest",C(None)),
                G(V("item"),"/observation/controlRasterDigest",C(None))))))
    bindings=[
        ("lift",call("read-exact",lift_pin,C("objects"),C("/payload/planarPhaseLift"))),
        ("calibration",call("read-exact",calibration_pin,C("objects"),C("/payload/planarPhaseLiftAdjudication"))),
        ("baseRevision",call("read-exact",R(namespace=C(namespace),revision=C("self"),object=C(entries["flow_source"])),
            C("mechanisms"),C("/payload/nativeModelRevision"))),
        ("liftDigest",{"op":"digest","domain":"owned-planar-phase-lift/v1","value":lift}),
        ("authority",Require(Both(Q("eq",actual_base,C(enrollment["baseModelRevision"])),
            Q("eq",G(lift,"/schema"),C("asterion.planar-phase-lift/1")),
            Q("eq",G(lift,"/kind"),C("fitted-harmonic-to-learned-source-latent")),
            Q("eq",G(lift,"/baseModelRevision"),actual_base),Q("eq",G(lift,"/channelOrder"),basis_name),
            Q("eq",G(lift,"/fitScope",C(None)),C(phase_fit_scope(plan))),
            Q("eq",G(lift,"/harmonics"),C(harmonics)),Q("eq",G(lift,"/latentChannels"),C(channels)),
            Q("eq",G(lift,"/fittingEvidence"),C(enrollment["fittingEvidence"])),
            Q("eq",G(lift,"/calibrationAuthority"),C({k:enrollment["calibration"][k] for k in ("namespace","object")})),
            Q("eq",G(calibration,"/schema"),C("asterion.planar-phase-lift-adjudication/1")),
            Q("eq",G(calibration,"/baseModelRevision"),actual_base),Q("eq",G(calibration,"/lift"),lift_pin),
            Q("eq",G(calibration,"/liftDigest"),V("liftDigest")),
            T(Q("eq",G(calibration,"/comparison"),C("true-vs-shuffled-phase-conditioned-native-latent")),C(True),
                independently_accepted_raster),
            _array(heldout), Q("eq",Map(heldout,G(V("item"),"/root")),evidence_rows),
            _all(heldout,Both(Q("ge",G(V("item"),"/truePhaseError"),C(0.0)),
                Q("lt",G(V("item"),"/truePhaseError"),G(V("item"),"/shuffledPhaseError")))),
            _array(weights),Q("eq",Len(weights),C(channels)),_array(bias),Q("eq",Len(bias),C(channels)),
            _all(weights,Both(_array(V("row")),Q("eq",Len(V("row")),C(phase_channels)),_all(V("row"),number(V("item")))),"row"),
            _all(bias,number(V("item"))),
            Q("gt",Len(Filter(weights,Q("gt",Len(Filter(V("row"),Q("gt",A("abs",V("item")),C(0.0)))),C(0)),"row")),C(0))),
            C(True),"actual-fitted-phase-lift-and-distinct-heldout-effect-for-the-same-owned-field")),
        ("anchorPhase",Call("planarShared.phase",I("/periodFrames"),I("/originFrame"))),
        ("phase",Call("planarSubframe.phase",V("anchorPhase"),I("/originFrame"),I("/offset")) if single_frame else V("anchorPhase")),
        ("source",Call("planarShared.source",lift,phase)),
        ("noise",Call("planarSubframe.noise",I("/seed"),V("anchorPhase"),I("/originFrame"),I("/offset")) if single_frame
            else Call("planarShared.noise",I("/seed"),phase)),
        ("native",Call("planarShared.context",I("/instruction"),I("/nativeConstruction"))),
        ("rendered",Call("planarShared.render",V("noise"),V("source"),V("native"))),
    ]
    if single_frame:
        bindings.append(("frame",G(native_invocation(namespace,entries["phase_frame"],R(media=G(V("rendered"),"/media"),
            localFrame=I("/localFrame"))),"/result")))
        return Program(L(bindings,R(schema=C("asterion.planar-learned-subframe-sample/1"),raster=G(V("frame"),"/raster"),
            localFrame=G(V("frame"),"/localFrame"),offset=I("/offset"),authority=R(baseModelRevision=actual_base,lift=lift_pin,
            calibration=calibration_pin),fitScope=G(lift,"/fitScope"),phaseFeatureDigest={"op":"digest",
                "domain":"owned-E04-subframe-actual-phase-input/v1","value":G(phase,"/phase")},conventionalRepeatAuthorized=C(False))),functions)
    body=L(bindings,R(schema=C("asterion.planar-phase-conditioned-window/1"),state=C("unaccepted-phase-conditioned-candidate"),
        phase=phase,sourceLatent=V("source"),latent=G(V("rendered"),"/latent"),media=G(V("rendered"),"/media"),liftPin=lift_pin,calibrationPin=calibration_pin,
        nativeModelRevision=actual_base,fitScope=G(lift,"/fitScope"),operatorEvidenceAcquired=C(True),
        rasterBindingProved=C(False),productionRepeatAuthorized=C(False)))
    return Program(body,functions)
