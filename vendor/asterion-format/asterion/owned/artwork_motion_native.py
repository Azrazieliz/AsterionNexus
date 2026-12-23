"""Owned E04 direct artwork correspondence, coupled deformation and sampling.

Planar control regions refer to actual source pixels. They are task-local
interpretations, not a reconstruction of hidden Character geometry. Every
selected Motion executes its own native sampling operation; the receiver owns
the joint constraint solve, protected-content policy and raster realization.
All emitted operations use the portable arithmetic/query/invocation substrate.
"""
from __future__ import annotations

from ..knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, finite, fail,
)
from ..knowledge_style import style_math
from ..knowledge_motion import period_functions, _rational
from .contracts import OwnedFault
from .resolver import object_schema
from .production_native import scoped_request, native_invocation


def artwork_schema(limits):
    """Finite variable-topology native image regions and actual contact maps."""
    number = {"type": "number", "maxDigits": 20}
    integer = {"type": "integer", "minimum": 0, "maxDigits": 20}
    label = {"type": "string", "minLength": 1, "maxLength": limits["label_bytes"]}
    arr = lambda row, maximum, minimum=0: {"type": "array", "items": row, "maxItems": maximum, "minItems": minimum}
    nullable = lambda row: {"oneOf": [{"type": "null"}, row]}
    vector = arr(number, 2, 2)
    evidence = arr(label, limits["evidence"], 1)
    locator = {"oneOf": [object_schema({"kind": {"const": "position"}}),
        object_schema({"kind": {"const": "point"}, "index": integer}),
        object_schema({"kind": {"const": "command-control"}, "command": integer,
            "coordinate": {"enum": ["point", "control", "control1", "control2"]}}),
        object_schema({"kind": {"const": "triangle-barycentric"}, "triangle": integer, "barycentric": arr(number, 3, 3)})]}
    point = object_schema({"position": vector, "coordinate": number})
    state_units = object_schema({"coordinate": label, "velocity": label, "force": label})
    region = object_schema({"id": label, "role": label, "points": arr(point, limits["points"], 3),
        "faces": arr(arr(integer, 3, 3), limits["triangles"], 1), "anchors": arr(integer, limits["points"]),
        "localFrame": object_schema({"basis": arr(vector, 2, 2), "layout": {"const": "columns"}}),
        "opacity": {**number, "minimum": 0, "maximum": 1}, "layer": integer,
        "responseUnits": nullable(object_schema({"stiffness": label, "damping": label})),
        "stateLawUnits": nullable(state_units), "evidence": evidence})
    target = object_schema({"kind": {"const": "point"}, "index": integer})
    transfer = {"oneOf": [object_schema({"sourceTriangle": integer, "barycentric": arr(number, 3, 3), "target": target}),
        object_schema({"weights": arr(object_schema({"index": integer, "weight": number}), limits["points"], 1), "target": target})]}
    binding = object_schema({"driver": label, "region": label, "sourceRecord": label, "sourceRole": label,
        "sourceUnits": label, "receiverUnits": label, "quantityUnitScale": {**number, "minimum": 1e-12},
        "forceUnitScale": nullable({**number, "minimum": 1e-12}),
        "sourceStateLawUnits": nullable(state_units), "receiverStateLawUnits": nullable(state_units),
        "positionUnitScale": {**number, "minimum": 1e-12}, "sourceOrigin": nullable(locator),
        "receiverOrigin": nullable(locator), "sourceLengthAnchors": arr(locator, 2), "receiverLengthAnchors": arr(locator, 2),
        "method": {"enum": ["basis", "barycentric", "cage"]}, "rows": arr(transfer, limits["points"]),
        "targetPoints": arr(integer, limits["points"]), "evidence": evidence})
    participant = object_schema({"region": label, "points": arr(object_schema({"point": integer, "weight": number}), limits["points"], 1)})
    contact = object_schema({"id": label, "kind": {"enum": ["attachment", "halfspace"]}, "left": participant,
        "right": nullable(participant), "offset": vector, "normal": vector, "evidence": evidence})
    from .artwork_motion_dynamics import dynamics_schema
    return object_schema({"schema": {"const": "asterion.artwork-motion/1"}, "regions": arr(region, limits["regions"], 1),
        "dynamics": nullable(dynamics_schema(limits)),
        "contacts": arr(contact, limits["contacts"]), "correspondences": arr(object_schema({
            "source": {**integer, "maximum": limits["motion_sources"] - 1}, "bindings": arr(binding, limits["drivers"], 1),
            "evidence": evidence}), limits["motion_sources"], 1), "evidence": evidence})


def _all(value, predicate, name="item"):
    return Q("eq", Len(Filter(value, predicate, name)), Len(value))


def _sum(value):
    return G({"op": "numeric.sum", "values": value}, "/value")


def _flat(value):
    return Fold(value, C([]), Concat(V("acc"), V("item")))


def _integer(value):
    return G(_rational(value), "/numerator")


def _one(page):
    return At(Require(Q("eq", Len(G(page, "/records")), C(1)), G(page, "/records"), "one-actual-artwork-Motion-record"), C(0))


def artwork_functions(namespace, plan, entries):
    policy = plan["artwork_profile"]
    limits = policy["limits"]
    numerical = policy["numerics"]
    for key in ("pivotTolerance", "rankTolerance", "contactTolerance", "seamTolerance", "minimumArea", "goalWeight", "maximumDisplacement"):
        if finite(numerical[key]) <= 0:
            raise OwnedFault("invalid_resource_profile", "Artwork composition needs actual positive native numerical bounds", field=key)
    if type(numerical["maximumActiveSetSteps"]) is not int or numerical["maximumActiveSetSteps"] < 1:
        raise OwnedFault("invalid_resource_profile", "Artwork contact solve requires its actual finite active-set bound")
    functions = style_math()
    from .mechanical_cooperation import scalar_functions
    functions.update(scalar_functions())
    period_functions(functions)
    define = lambda name, parameters, body: functions.update({"artwork." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call("artwork." + name, *args)
    scalar = lambda expression: G({"op": "match", "value": expression, "pattern": {"$var": "number", "$type": "number"}}, "/matched")
    index = lambda value, extent: Both(Q("ge", value, C(0)), Q("lt", value, extent), Q("eq", Z("rem", value, C(1)), C(0)))
    source = V("source")
    sample_inputs = lambda times, start, end, receiver, correspondence, drivers, periods, intensities: R(times=times, start=start, end=end,
        receiver=C(None), correspondence=C(None), receiverState=receiver, correspondenceState=correspondence, drivers=drivers, periods=periods, intensities=intensities)
    foreign = lambda inputs: {"op": "native.invoke", "request": scoped_request(source, operation=G(source, "/operation"), inputs=inputs)}
    read = lambda identity: {"op": "native.query", "request": scoped_request(source, operation=C("get"), kind=C("objects"), id=identity, limit=C(1))}
    observed = foreign(sample_inputs(C([0, 1]), C(0), C(1), C(None), C(None), G(source, "/drivers", C(None)), G(source, "/periods", C(None)), G(source, "/intensities", C(None))))
    prototypes = Map(G(V("observed"), "/result/fields"), R(driver=G(V("field"), "/id"),
        record=_one(read(At(G(V("profile"), "/payload/data/motion/retargeting/prototypes"), G(V("field"), "/id"))))), "field")
    define("observe", ["source"], L([("observed", observed), ("pin", G(V("observed"), "/result/source")),
        ("pinCheck", Require(Both(Q("eq", G(V("pin"), "/namespace"), G(source, "/namespace")),
            Q("eq", G(V("pin"), "/revision"), G(source, "/revision")),
            Q("eq", G(V("observed"), "/result/state"), C("native-sampled-fields")),
            Q("eq", G(V("observed"), "/result/receiverModified", C(None)), C(False)),
            Q("eq", G(V("observed"), "/result/sourceAuthorityUnchanged", C(None)), C(True)),
            Q("eq", G(V("observed"), "/result/retargeting", C(None)), C(None))), C(True), "actual-sampled-Motion-export-and-pin")),
        ("profile", _one(read(G(V("pin"), "/object")))), ("prototypes", prototypes)],
        R(source=source, pin=V("pin"), profile=V("profile"), prototypes=V("prototypes"), observation=V("observed"),
            sourceObservationOnly=C(True), canonicalAuthorityChanged=C(False))))
    define("sources", ["sources"], Require(Both(Q("le", Len(V("sources")), C(limits["motion_sources"])),
        Q("eq", Len({"op": "unique", "value": Map(V("sources"), R(namespace=G(V("item"), "/namespace"), revision=G(V("item"), "/revision"),
            operation=G(V("item"), "/operation")))}), Len(V("sources")))),
        Map(V("sources"), call("observe", V("source")), "source"), "distinct-bounded-actual-Motion-clips"))

    # Source SHA comes from the actual decoder, not a predicted plan field.
    # Native frame identity includes the retained source extent and content.
    point_count = Len(G(V("region"), "/points"))
    admitted_region = Require(Both(Q("gt", point_count, C(2)), Q("le", point_count, C(limits["points"])),
        Q("gt", Len(G(V("region"), "/faces")), C(0)), Q("le", Len(G(V("region"), "/faces")), C(limits["triangles"])),
        _all(G(V("region"), "/points"), Both(Q("eq", Len(G(V("item"), "/position")), C(2)),
            _all(G(V("item"), "/position"), scalar(V("item"))), scalar(G(V("item"), "/coordinate")))),
        _all(G(V("region"), "/faces"), Both(Q("eq", Len(V("face")), C(3)), Q("eq", Len({"op": "unique", "value": V("face")}), C(3)),
            _all(V("face"), index(V("item"), point_count))), "face"),
        _all(G(V("region"), "/anchors"), index(V("item"), point_count)),
        Q("ge", G(V("region"), "/opacity"), C(0.0)), Q("le", G(V("region"), "/opacity"), C(1.0)),
        Q("gt", Len(G(V("region"), "/evidence")), C(0))),
        Merge(V("region"), R(frame=V("frame"), units=C("px"), velocityUnits=C("px/s"),
            pointOffset=G(V("acc"), "/count"), sourceAuthority=C("task-local-interpretation-of-original-pixels"))),
        "actual-bounded-planar-region-geometry-and-anchors")
    assembled_regions = Fold(G(V("artwork"), "/regions"), R(regions=C([]), count=C(0)),
        L([("region", admitted_region)], R(regions=Concat(G(V("acc"), "/regions"), List(V("region"))),
            count=Z("add", G(V("acc"), "/count"), Len(G(V("region"), "/points"))))), "region")
    define("admit", ["artwork", "source", "sources"], L([
        ("frame", Concat(C("artwork:"), {"op": "digest", "domain": "owned-artwork-frame/v1", "value":
            R(source=G(source, "/sourceSha256"), extent=G(source, "/pixels/shape"))})), ("assembled", assembled_regions)],
        Require(Both(Q("eq", G(V("artwork"), "/schema"), C("asterion.artwork-motion/1")),
            Q("gt", Len(G(V("artwork"), "/regions")), C(0)), Q("le", Len(G(V("artwork"), "/regions")), C(limits["regions"])),
            Q("le", G(V("assembled"), "/count"), C(limits["total_points"])),
            Q("eq", Len({"op": "unique", "value": Map(G(V("artwork"), "/regions"), G(V("item"), "/id"))}), Len(G(V("artwork"), "/regions"))),
            Q("le", Len(G(V("artwork"), "/contacts")), C(limits["contacts"])),
            Q("eq", Len(G(V("artwork"), "/correspondences")), Len(V("sources"))),
            Q("eq", Len({"op": "unique", "value": Map(G(V("artwork"), "/correspondences"), G(V("item"), "/source"))}), Len(V("sources"))),
            _all(G(V("artwork"), "/correspondences"), index(G(V("item"), "/source"), Len(V("sources"))))),
            Merge(V("artwork"), R(regions=G(V("assembled"), "/regions"), pointCount=G(V("assembled"), "/count"),
                frame=V("frame"), sourceSha256=G(source, "/sourceSha256"), originalPixelsUnchanged=C(True),
                interpretationState=C("inferred-native-correspondence-requires-independent-evidence"))),
            "complete-distinct-native-artwork-and-Motion-correspondence-scope")))
    define("region", ["artwork", "identity"], L([("regions", Filter(G(V("artwork"), "/regions"), Q("eq", G(V("item"), "/id"), V("identity"))))],
        At(Require(Q("eq", Len(V("regions")), C(1)), V("regions"), "actual-selected-artwork-region"), C(0))))
    rest = _flat(Map(G(V("artwork"), "/regions"), Map(G(V("region"), "/points"), G(V("item"), "/position")), "region"))
    define("rest", ["artwork"], rest)
    define("receiver", ["artwork", "source", "sources"], L([("rest", call("rest", V("artwork"))), ("extent", Z("mul", Len(V("rest")), C(2)))],
        R(schema=C("asterion.motion-receiver-state/1"), native=R(regions=Obj(Map(G(V("artwork"), "/regions"),
            List({"op": "digest", "domain": "owned-artwork-region/v1", "value": G(V("item"), "/id")},
                Merge(V("item"), R(channelCapacity=V("extent"))))))),
            qBinding=R(coordinates=_flat(V("rest")), velocity=T(Q("eq", G(V("artwork"), "/dynamics", C(None)), C(None)),
                Map(Range(C(0), V("extent")), C(0.0)), G(V("artwork"), "/dynamics/initialVelocity")),
                coordinateUnits=Map(Range(C(0), V("extent")), C("px")), velocityUnits=Map(Range(C(0), V("extent")), C("px/s")),
                forceUnits=Map(Range(C(0), V("extent")), C("image-coordinate-load")), frame=G(V("artwork"), "/frame")),
            # The live handle remains on the source read, never in the
            # correspondence identity. Lease renewal does not change the
            # pixels, exact source revision or receiver-native coordinates.
            provenance=R(sourceImage=G(source,"/resourcePin"), sourceSha256=G(source, "/sourceSha256"),
                sourcePins=Map(V("sources"), G(V("item"), "/pin")), nativePlanDigest={"op": "digest", "domain": "owned-artwork-plan/v1", "value": V("artwork")},
                canonicalAuthority=C(False)))))
    region_index = Filter(Range(C(0), Len(G(V("artwork"), "/regions"))), Q("eq", G(At(G(V("artwork"), "/regions"), V("item")), "/id"), G(V("binding"), "/region")))
    prototype_field = Filter(G(V("observation"), "/observation/result/fields"), Q("eq", G(V("item"), "/id"), G(V("binding"), "/driver")))
    channels = _flat(Map(V("targets"), List(Z("mul", Z("add", G(V("region"), "/pointOffset"), V("item")), C(2)),
        Z("add", Z("mul", Z("add", G(V("region"), "/pointOffset"), V("item")), C(2)), C(1)))))
    binding = L([("regionIndex", At(Require(Q("eq", Len(region_index), C(1)), region_index, "actual-Motion-artwork-region-index"), C(0))),
        ("region", At(G(V("artwork"), "/regions"), V("regionIndex"))),
        ("field", At(Require(Q("eq", Len(prototype_field), C(1)), prototype_field, "actual-selected-Motion-driver"), C(0))),
        ("targets", T(Q("eq", G(V("field"), "/nativeDriver/retarget/valueKind"), C("regional-offset")),
            Map(G(V("binding"), "/rows"), Require(Q("eq", G(V("item"), "/target/kind"), C("point")), G(V("item"), "/target/index"), "planar-field-needs-actual-point-locators")),
            G(V("binding"), "/targetPoints")))],
        Require(Both(Q("eq", Len({"op": "unique", "value": V("targets")}), Len(V("targets"))),
            _all(V("targets"), index(V("item"), Len(G(V("region"), "/points"))))),
            Merge(V("binding"), R(receiverRole=G(V("region"), "/role"),
                receiverRecord=Concat(C("/regions/"), {"op": "digest", "domain": "owned-artwork-region/v1", "value": G(V("region"), "/id")}),
                receiverChannels=T(Q("in", G(V("field"), "/effect"), C(["force", "soft-trajectory", "hard-contact"])), channels, C(None)))),
            "actual-target-point-correspondence-and-coordinate-incidence"))
    define("correspondence", ["artwork", "observation", "sourceIndex", "receiver"], L([
        ("matches", Filter(G(V("artwork"), "/correspondences"), Q("eq", G(V("item"), "/source"), V("sourceIndex")))),
        ("mapping", At(Require(Q("eq", Len(V("matches")), C(1)), V("matches"), "one-actual-artwork-source-map"), C(0))),
        ("ids", Map(G(V("mapping"), "/bindings"), G(V("item"), "/driver"))),
        ("distinct", Require(Q("eq", Len({"op": "unique", "value": V("ids")}), Len(V("ids"))), C(True), "distinct-native-artwork-driver-map")),
        ("bindings", Obj(Map(G(V("mapping"), "/bindings"), List(G(V("binding"), "/driver"), binding), "binding")))],
        R(schema=C("asterion.motion-correspondence/1"), source=G(V("observation"), "/pin"),
            receiver=R(kind=C("supplied-native-state"), digest={"op": "digest", "domain": "motion-receiver-state/v1", "value": V("receiver")}),
            bindings=V("bindings"), provenance=R(evidence=G(V("mapping"), "/evidence"), receiver=G(V("receiver"), "/provenance")))))

    if plan.get("observedArtworkLayers"):
        from .animation_original_layers import observed_layer_functions
        functions.update(observed_layer_functions(plan["observedArtworkLayers"]))
    # The complete verified source-plane inventory, not merely an
    # authority string, authorizes a decode-free appearance path. Exact
    # plan/pixel scope can be reopened after correction and restart.
    from .animation_original_layers import recomposition_inventory
    original_bases=recomposition_inventory(plan.get("observedArtworkLayers",()))
    bases=Filter(C(original_bases),Both(Q("eq",G(V("item"),"/artworkSha256"),G(V("source"),"/sourceSha256",C(None))),
        Q("eq",G(V("item"),"/authoritySha256"),G(V("artwork"),"/sourceLayerObservation/mediaSha256",C(None)))))
    match_region=Filter(V("planes"),Both(Q("eq",G(V("item"),"/region"),G(V("region"),"/id")),
        Q("eq",G(V("item"),"/layer"),G(V("region"),"/layer"))))
    define("original-recomposition",["source","artwork"],L([("matching",bases)],
        T(Q("eq",Len(V("matching")),C(1)),L([("basis",At(V("matching"),C(0))),("planes",G(V("basis"),"/planes")),
            ("regions",G(V("artwork"),"/regions"))],
            T(Both(Q("eq",Len(V("regions")),Len(V("planes"))),
                _all(V("regions"),Q("eq",Len(match_region),C(1)),"region")),
                V("basis"),C(None))),C(None))))
    define("original-completion-input",["frames"],R(
        shape=Concat(C([1,policy["channels"]]),List(V("frames")),C(plan["extent"][-2:])),
        values=C(None),authority=C("complete-original-material-no-completion")))

    from .artwork_free_actions import functions as free_action_functions
    functions.update(free_action_functions(policy))
    _schedule_functions(functions, define, call, policy)
    _coupled_functions(functions, define, call, numerical)
    _appearance_functions(functions, define, call)
    local_fallback=plan.get("animation_windows",{}).get("sourceChartFallback")
    if local_fallback is not None and "artwork_chart_fallback" not in entries:
        raise OwnedFault("incomplete_plan","Verified E04 material source needs its actual native same-chart preparation")
    _raster_functions(functions, define, call, plan, numerical,
        local_native=(namespace,entries["artwork_chart_fallback"]) if local_fallback is not None else None)
    # The tiled raster kernel is still the default for ordinary artwork.
    # An enrolled material compositor produces additional sample/geometry
    # evidence consumed by the sealed window retainer. Do not silently
    # replace it with a native graphical path that omits that contract.
    material=plan.get("animation_windows",{}).get("revealedMaterialContinuity")
    if "artwork_raster" in entries and material is None:
        pose=V("poseTime")
        time_cells=call("cells",V("artwork"),G(At(G(V("solved"),"/frames"),pose),"/points"),G(V("sampled"),"/fields"),pose)
        raster_params=["artwork","sampled","solved","source","completion","origin","count","emitMedia"]
        define("raster-input",raster_params,L([
            ("last",Z("add",V("origin"),V("count"))),
            ("scope",Require(Both(G(V("solved"),"/converged"),Q("gt",V("count"),C(0)),
                Q("le",V("last"),Len(G(V("solved"),"/frames"))),
                _all(G(V("sampled"),"/fields"),Q("in",G(V("item"),"/effect"),
                    C(["displacement","soft-trajectory","hard-contact","force","opacity","flow","pigment"])))),
                C(True),"native-raster-uses-the-actual-retained-planar-path-and-supported-motion-fields")),
            ("originCells",call("cells",V("artwork"),call("rest",V("artwork")),C([]),C(0))),
            ("posedCells",Map(Range(V("origin"),V("last")),time_cells,"poseTime")),
        ],R(source=R(pixels=G(V("source"),"/pixels"),
            locality=R(editable=G(V("source"),"/locality/editable")),sourceSha256=G(V("source"),"/sourceSha256"),
            originalLayerAuthority=G(V("artwork"),"/sourceLayerObservation/mediaSha256",C(None)),
            preferLocalChartMaterial=G(V("source"),"/preferLocalChartMaterial",C(False)),
            reappearanceProbes=G(V("source"),"/reappearanceProbes",C([]))),
            completion=V("completion"),originalCells=V("originCells"),frames=V("posedCells"),origin=V("origin"),emitMedia=V("emitMedia"))))
        define("raster-native-call",raster_params,G(native_invocation(namespace,entries["artwork_raster"],
            call("raster-input",*(V(name) for name in raster_params))),"/result"))
        if "artwork_material_demand" in entries and plan.get("short_planar_layer_completion") is not None:
            define("material-reveal-demand",["artwork","sampled","solved","source"],
                Merge(G(native_invocation(namespace,entries["artwork_material_demand"],call("raster-input",
                    V("artwork"),V("sampled"),V("solved"),V("source"),C(None),C(0),
                    Z("add",G(V("sampled"),"/frameCount"),C(1)),C(False))),"/result"),
                    R(preferLocalChartMaterial=G(V("source"),"/preferLocalChartMaterial",C(False)))))
        if plan.get("windowed_rest_material_demand") and "artwork_material_demand_window" in entries:
            define("material-reveal-window",["artwork","sampled","solved","source","origin","count"],
                G(native_invocation(namespace,entries["artwork_material_demand_window"],call("raster-input",
                    V("artwork"),V("sampled"),V("solved"),V("source"),C(None),V("origin"),V("count"),C(False))),"/result"))
        define("render-window",["artwork","sampled","solved","source","completion","origin"],L([
            ("remaining",Z("sub",G(V("sampled"),"/frameCount"),V("origin"))),
            ("real",T(Q("lt",V("remaining"),C(plan["extent"][0])),V("remaining"),C(plan["extent"][0]))),
        ],call("raster-native-call",V("artwork"),V("sampled"),V("solved"),V("source"),V("completion"),V("origin"),V("real"),C(True))))
        define("render-terminal",["artwork","sampled","solved","source","completion"],
            G(call("raster-native-call",V("artwork"),V("sampled"),V("solved"),V("source"),V("completion"),
                G(V("sampled"),"/frameCount"),C(1),C(False)),"/inspection"))
        if "animation_windows" not in plan:
            define("render",["artwork","sampled","solved","source","completion"],L([
                ("scope",Require(Q("eq",G(V("sampled"),"/frameCount"),C(plan["extent"][0])),C(True),
                    "native-short-planar-output-covers-every-actual-playback-tick")),
                ("window",call("render-window",V("artwork"),V("sampled"),V("solved"),V("source"),V("completion"),C(0))),
                ("terminal",call("render-terminal",V("artwork"),V("sampled"),V("solved"),V("source"),V("completion"))),
            ],R(media=G(V("window"),"/media"),frameProvenance=G(V("window"),"/frameProvenance"),
                inspection=R(start=G(V("window"),"/inspection"),end=V("terminal"),endpointIsPlaybackFrame=C(False)),
                sampling=C("native-layered-inverse-original-sampling"),sourceSha256=G(V("source"),"/sourceSha256"),
                inferredPixels=_sum(Map(G(V("window"),"/frameProvenance"),G(V("item"),"/inferredPixels"))),
                protectedOriginalPixels=C("exact-input-values"),independentAppearanceAndTemporalVerification=C("required"))))
    from .artwork_motion_dynamics import functions as dynamic_functions
    functions.update(dynamic_functions(namespace, entries["artwork_cycle"], numerical, entries.get("artwork_force_window"),
        entries.get("artwork_feedback_curve"), "artwork_static_contact" in entries))
    from .artwork_motion_inverse_native import short_inverse_functions
    functions.update(short_inverse_functions(namespace, entries["artwork_cycle"]))
    define("finish-setup",["prepared","solved","nativeConstruction","encoded"],L([
        ("construction",Call("construction.context",R(nativeConstruction=V("nativeConstruction"),
            artwork=G(V("prepared"),"/artwork"),sampledMotionFields=G(V("prepared"),"/sampled/fields"),
            solvedPlanarTrajectory=V("solved")),G(V("encoded"),"/context"),G(V("encoded"),"/mask")))],
        R(artwork=G(V("prepared"),"/artwork"),receiver=G(V("prepared"),"/receiver"),sources=G(V("prepared"),"/sources"),
            sampled=G(V("prepared"),"/sampled"),solved=V("solved"),context=G(V("construction"),"/context"),mask=G(V("construction"),"/mask"),
            nativeState=G(V("construction"),"/retained"),kinematicControls=G(V("solved"),"/kinematicControls",C([])),
            sourceAuthorityUnchanged=C(True),receiverTrainingRequired=C(False))))
    prepared=V("prepared")
    prior_state=G(prepared,"/priorAnimation",C(None))
    active_controls=G(prepared,"/controls")
    earlier_controls=G(prepared,"/priorControls")
    has_new=Q("gt",Len(active_controls),C(0))
    has_previous=Q("gt",Len(earlier_controls),C(0))
    signed_loads=G(prior_state,"/physicalCorrection/loads",C(None))
    define("solve-short-physical-correction",["prepared"],L([
        ("authority",Require(Both(Q("eq",G(prior_state,"/schema"),C("asterion.native-animation-state/1")),
            Q("eq",G(prior_state,"/operation"),C(plan.get("operation"))),G(prior_state,"/motionBound"),
            Q("ne",G(prior_state,"/motionBoundary",C(None)),C(None)),
            Q("eq",has_previous,Q("ne",signed_loads,C(None)))),C(True),"complete-signed-short-physical-parent-and-load-authority")),
        ("artwork",G(prepared,"/artwork")),("sampled",G(prepared,"/sampled")),
        ("targets",call("correction-targets",V("artwork"),V("sampled"),active_controls,G(prepared,"/edit"),earlier_controls)),
    ],T(has_new,call("solve-short-physical-inverse",prepared,G(prior_state,"/motionBoundary"),signed_loads,V("targets")),
        call("verify-physical-correction",V("artwork"),V("targets"),
            call("replay-physical-loads",prepared,signed_loads),signed_loads))))
    define("solve-prepared",["prepared"],T(G(prepared,"/physical"),
        call("attach-feedback-envelope",G(prepared,"/sampled"),
            T(Either(has_new,has_previous),call("solve-short-physical-correction",prepared),
                call("dynamic-solve",G(prepared,"/artwork"),G(prepared,"/sampled"),G(prepared,"/receiver")))),
        call("solve-with-targets",G(prepared,"/artwork"),G(prepared,"/sampled"),
            active_controls,G(prepared,"/edit"),earlier_controls)))
    if "artwork_static_contact" in entries:
        # The independent observer consumes original topology and anchors,
        # not the QP solver's effective coefficients or sampled residuals.
        define("continuous-contacts", ["artwork", "frames", "times"], L([
            ("regions", Map(G(V("artwork"),"/regions"), R(id=G(V("region"),"/id"),anchors=G(V("region"),"/anchors"),faces=G(V("region"),"/faces"),
                positions=Map(G(V("region"),"/points"),G(V("item"),"/position"))), "region")),
            ("phase", Map(V("frames"), R(coordinates=G(V("item"),"/coordinates"), velocity=G(V("item"),"/velocity"))))],
            G(native_invocation(namespace,entries["artwork_static_contact"],
                R(times=V("times"),frames=V("phase"),regions=V("regions"),contacts=G(V("artwork"),"/contacts"))),"/result")))
    if "artwork_observe" in entries:
        # The QP path has already produced real positions and velocities. Its
        # source-owned flux/event equations are measured on those exact paths,
        # through the same independent interval observer as physical dynamics.
        retained=functions["artwork.finish-frames"]["body"]
        clocks=G(V("sampled"),"/times")
        segment=L([("start",At(clocks,Z("sub",V("index"),C(1)))),("end",At(clocks,V("index")))],
            R(integration=R(observations=G(native_invocation(namespace,entries["artwork_observe"],R(
                previous=At(G(V("computed"),"/frames"),Z("sub",V("index"),C(1))),current=At(G(V("computed"),"/frames"),V("index")),
                time=_rational(V("start"),floating=True),dt=_rational(V("end"),offset=_rational(V("start"),scale=C(-1)),floating=True),
                clock=R(start=V("start"),end=V("end"),units=C("s")),trajectory=R(interpolation=C("cubic-hermite")),
                controlReceipts=G(V("sampled"),"/calls"))),"/result/observations"))))
        functions["artwork.finish-frames"]["body"]=L([("computed",retained)],Merge(V("computed"),
            R(observationFrames=Map(Range(C(1),Len(clocks)),segment,"index"))))
    return functions


def artwork_plan(namespace, plan, entries, inputs, prior_controls=None, prior_animation=None):
    """Resolve actual scope and global source fields before choosing a solver."""
    from .artwork_motion_placement_native import PORT
    prior_controls = C([]) if prior_controls is None else prior_controls
    prior_animation = C(None) if prior_animation is None else prior_animation
    native_count = plan["context_shape"][1] + plan["construction_profile"]["nodes"]
    source_count = plan["artwork_context_count"]
    width = plan["context_width"]
    observation_context = R(source=R(handle=G(V("source_state"), "/handle"), sha256=G(V("source_state"), "/sourceSha256"),
        extent=G(V("source_state"), "/pixels/shape")), motionSources=V("sources"), nativeConstruction=G(inputs, "/nativeConstruction", C(None)))
    source_context = G(native_invocation(namespace, entries["artwork_source"], R(media=G(V("source_state"), "/pixels"))), "/result/outputs/context")
    proposal = L([("observations", Call("construction.context", observation_context, G(V("original_encoded"), "/context"), G(V("original_encoded"), "/mask"))),
        ("visual",source_context),("decoded", G(native_invocation(namespace, entries["artwork_plan"], R(
        context_tensor=R(shape=C([1, native_count + source_count, width]), values=Concat(G(V("observations"), "/context/values"), G(V("visual"), "/values"))),
        context_mask=R(shape=C([1, 1, 1, native_count + source_count]), values=Concat(G(V("observations"), "/mask/values"), C([1.0] * source_count))))), "/result"))],
        G(Call("choose", V("decoded"), G(inputs, "/seed"), G(inputs, "/deterministic")), "/value"))
    if plan.get("observedArtworkLayers"):
        proposal=L([("originalLayout",Call("artwork.observed-original-layout",V("source_state"),V("sources")))],
            T(Q("ne",V("originalLayout"),C(None)),V("originalLayout"),proposal))
    duration=G(inputs,"/duration")
    count=G(inputs,"/frameCount",C(plan["artwork_profile"]["frames"]))
    clipped=Call("artwork.sample-clock",V("artwork"),V("receiver"),V("sources"),duration,count,G(inputs,"/"+PORT,C([])))
    combined=L([("clips",clipped)],Merge(V("clips"),R(fields=Concat(G(V("clips"),"/fields"),G(V("originalActions"),"/fields")),
        authoredPlayback=G(V("originalActions"),"/authoredPlayback"))))
    overlap_mode=G(inputs,"/motionOverlapMode",C("source"))
    overlap_balance=G(inputs,"/motionOverlapFirstWeight",C(.5))
    raw_sampled=T(Q("eq",V("originalActions"),C(None)),clipped,
        T(Q("eq",Len(V("sources")),C(0)),V("originalActions"),combined))
    return L([("sources", Call("artwork.sources", G(inputs, "/motionSources", C([])))),
        ("sourceRequired", Require(Q("ne", V("source_state"), C(None)), C(True), "actual-source-artwork-for-native-animation")),
        ("proposal", T(Q("eq", G(inputs, "/nativeArtwork", C(None)), C(None)), proposal, G(inputs, "/nativeArtwork"))),
        ("artwork", Call("artwork.admit", V("proposal"), V("source_state"), V("sources"))),
        ("receiver", Call("artwork.receiver", V("artwork"), V("source_state"), V("sources"))),
        ("actions",Call("artwork.free.request",inputs,count)),
        ("originalActions",T(Q("gt",Len(V("actions")),C(0)),
            Call("artwork.free.timeline",V("artwork"),V("actions"),duration,count),C(None))),
        ("placementScope",Require(Either(Q("gt",Len(V("sources")),C(0)),Q("eq",Len(G(inputs,"/"+PORT,C([]))),C(0))),
            C(True),"a-native-Motion-placement-still-requires-a-live-clip")),
        ("rawSampled",raw_sampled),
        ("blendScope",Require(T(Q("eq",overlap_mode,C("joint-blend")),Both(
            Q("eq",Len(V("sources")),C(2)),Q("eq",Len(G(V("rawSampled"),"/calls")),C(2)),
            Q("eq",Len(V("actions")),C(0)),Q("eq",Len(G(V("rawSampled"),"/placements",C([]))),C(0))),C(True)),
            C(True),"joint-kinematic-Motion-blend-needs-two-actual-independent-ordinary-clips-on-the-same-clock")),
        ("sampled",Merge(V("rawSampled"),R(motionOverlapMode=overlap_mode,
            fields=Call("artwork.admit-ordinary-motion-overlap",G(V("rawSampled"),"/fields"),overlap_mode,overlap_balance)))),
        ("edit", G(inputs, "/nativeAnimationCorrection", C(None))),
        ("controls", G(V("edit"), "/kinematicTargets", C([]))),
        ("physical", Either(Q("ne", G(V("artwork"), "/dynamics", C(None)), C(None)),
            Q("gt", Len(Filter(G(V("sampled"), "/fields"), Either(Q("in", G(V("item"), "/effect"), C(["force", "soft-trajectory"])),
                Q("ne", G(V("item"), "/nativeDriver/stateLaw", C(None)), C(None))))), C(0)))),
        ("overlapScope",Require(T(Q("in",overlap_mode,C(["disjoint-axes","joint-blend"])),Q("eq",V("physical"),C(False)),C(True)),
            C(True),"receiver-Motion-composition-is-kinematic-not-a-change-to-signed-physical-actuation")),
        ("authoredScope",Require(T(Q("ne",V("originalActions"),C(None)),Q("eq",V("physical"),C(False)),C(True)),
            C(True),"owner-timed-knot-kinematics-are-not-undeclared-physical-actuation")),
    ],R(artwork=V("artwork"),receiver=V("receiver"),sources=V("sources"),sampled=V("sampled"),physical=V("physical"),
        sourceSha256=G(V("source_state"),"/sourceSha256"),
        controls=V("controls"),edit=V("edit"),priorControls=prior_controls,priorAnimation=prior_animation))


def prepare_artwork(namespace, plan, entries, inputs, prior_controls=None, prior_animation=None, prior_artwork=None):
    """Ordinary E04 uses the same admitted plan and solver as its task path."""
    prior_artwork=C(None) if prior_artwork is None else prior_artwork
    signed_inputs=T(Q("eq",prior_artwork,C(None)),inputs,Merge(inputs,R(nativeArtwork=prior_artwork)))
    return L([("corrected_request",signed_inputs),
        ("prepared",artwork_plan(namespace,plan,entries,V("corrected_request"),prior_controls,prior_animation)),
        ("solved",Call("artwork.solve-prepared",V("prepared")))],
        Call("artwork.finish-setup",V("prepared"),V("solved"),G(inputs,"/nativeConstruction",C(None)),V("original_encoded")))


def _schedule_functions(functions, define, call, policy):
    from ..knowledge_providers import motion_program_functions
    from .artwork_motion_placement_native import placement_functions
    from .artwork_motion_force_placement_native import EXTERNAL, external_force
    from .artwork_motion_soft_placement_native import SOFT, MIXED, soft_target
    functions.update(motion_program_functions())
    functions.update(placement_functions(policy))
    frames = policy["frames"]
    if type(frames) is not int or frames < 2 or type(policy["maximumCycles"]) is not int or policy["maximumCycles"] < 1:
        raise OwnedFault("invalid_resource_profile", "Artwork needs an actual positive clock and cycle-search scope")
    # The source has already admitted an explicitly selected period. A
    # closed artwork must use that exact period, not let the automatic
    # common-cycle search silently choose a different one.
    placement=V("placement")
    placed=Q("ne",placement,C(None))
    effects=G(placement,"/effectScope",C(None))
    physical_scopes=C([EXTERNAL,SOFT,MIXED])
    rephase_force=lambda field:Both(Q("in",effects,C([EXTERNAL,MIXED])),external_force(field))
    rephase_soft=lambda field:Both(Q("in",effects,C([SOFT,MIXED])),soft_target(field))
    choices = Map(G(V("observation"), "/observation/result/fields"), L([
        ("driver", G(V("field"), "/nativeDriver")),
        ("requested", G(V("observation"), "/source/periods", C(None))),
        ("explicit", T(Q("eq", V("requested"), C(None)), C(False),
            Q("in", G(V("field"), "/id"), {"op": "keys", "value": V("requested")}))),
        ("choice", T(placed, Call("artwork.place.period-choice", V("field"), V("duration"), placement),
            Call("motion.period-choice",
            T(V("explicit"), Merge(V("driver"), R(periodInterval=C(None))), V("driver")),
            V("duration"), C(policy["maximumCycles"])))),
        ("choice", T(V("explicit"), Merge(V("choice"), R(
            originalPeriod=G(V("driver"), "/periodRetiming/originalPeriod", G(V("driver"), "/period")),
            admittedInterval=G(V("driver"), "/periodInterval", C(None)), ownerSelected=C(True),
            ownerSelectedSourcePeriod=At(V("requested"), G(V("field"), "/id")))), V("choice")))],
        Require(G(V("choice"), "/valid"), R(driver=G(V("field"), "/id"), choice=V("choice")),
            "actual-selected-artwork-duration-within-every-Motion-period-envelope")), "field")
    sample_inputs = R(times=V("sourceTimes"), start=T(placed,G(placement,"/sourceTimeShift"),C(0)),
        end=T(placed,_rational(V("duration"),offset=G(placement,"/sourceTimeShift")),V("duration")),
        receiver=C(None), correspondence=C(None),
        receiverState=V("receiver"), correspondenceState=V("correspondence"),
        drivers=G(G(V("observation"), "/source"), "/drivers", C(None)),
        intensities=G(V("observation"), "/source/intensities", C(None)),
        periods=V("selectedPeriods"))
    invocation = {"op": "native.invoke", "request": scoped_request(G(V("observation"), "/source"),
        operation=G(V("observation"), "/source/operation"), inputs=sample_inputs)}
    actual_fields=G(V("sampled"),"/fields")
    actual_field=V("item")
    actual_id=G(actual_field,"/id")
    bound_periods=V("selectedPeriods")
    placement_source_check=Both(Q("eq",Len(actual_fields),Len(V("choices"))),
        Q("eq",Len({"op":"unique","value":Map(actual_fields,actual_id)}),Len(V("choices"))),
        _all(actual_fields,Both(T(Q("in",effects,physical_scopes),
            Either(rephase_force(actual_field),rephase_soft(actual_field)),
            Both(Q("eq",G(actual_field,"/effect"),C("displacement")),
            Q("eq",G(actual_field,"/nativeDriver/composition",C("exclusive")),C("additive")),
            Q("eq",G(actual_field,"/nativeDriver/stateLaw",C(None)),C(None)),
            Q("eq",G(actual_field,"/observationPlan",C(None)),C(None)))),
            Q("in",actual_id,{"op":"keys","value":bound_periods}),
            Q("eq",G(actual_field,"/nativeDriver/period"),At(bound_periods,actual_id)))))
    # Rebind the returned transfer, not merely the invocation's requested
    # arguments or its echoed Motion pin. The exact already admitted receiver
    # and correspondence are content-addressed in K06's native operation.
    native_transfer=G(V("sampled"),"/retargeting",C(None))
    exact_receiver=G(V("correspondence"),"/receiver")
    exact_correspondence=R(kind=C("supplied-native-state"),
        digest={"op":"digest","domain":"motion-correspondence-state/v1","value":V("correspondence")})
    exact_q={"op":"digest","domain":"motion-receiver-q/v1","value":G(V("receiver"),"/qBinding")}
    actual_pin=G(V("observation"),"/pin")
    receiver_bound=Both(
        Q("eq",G(V("sampled"),"/receiverModified",C(None)),C(False)),
        Q("eq",G(V("sampled"),"/sourceAuthorityUnchanged",C(None)),C(True)),
        Q("eq",G(native_transfer,"/state",C(None)),C("native-retarget-candidate")),
        Q("eq",G(native_transfer,"/source",C(None)),actual_pin),
        Q("eq",G(native_transfer,"/receiver",C(None)),exact_receiver),
        Q("eq",G(native_transfer,"/correspondence",C(None)),V("correspondencePin")),
        Q("eq",G(native_transfer,"/receiverModified",C(None)),C(False)),
        Q("eq",G(native_transfer,"/sourceAuthorityUnchanged",C(None)),C(True)),
        _all(actual_fields,Both(
            Q("eq",G(actual_field,"/source",C(None)),actual_pin),
            Q("eq",G(actual_field,"/receiver",C(None)),exact_receiver),
            Q("eq",G(actual_field,"/coordinateBinding/scope",C(None)),C("receiver-native")),
            Q("eq",G(actual_field,"/coordinateBinding/sourceBinding/qBindingDigest",C(None)),V("receiverQ")),
            Q("eq",G(actual_field,"/coordinateBinding/sourceBinding/canonicalAuthority",C(None)),C(False)),
            Q("eq",G(actual_field,"/transfer/state",C(None)),C("native-correspondence-transferred")),
            Q("eq",G(actual_field,"/transfer/id",C(None)),actual_id),
            Q("eq",G(actual_field,"/transfer/receiver",C(None)),exact_receiver),
            Q("eq",G(actual_field,"/transfer/correspondence",C(None)),V("correspondencePin")),
            Q("eq",G(actual_field,"/transfer/originalReceiverUnchanged",C(None)),C(True)))))
    samples = L([("slot",At(V("callSlots"),V("sampleCallIndex"))),
        ("sourceIndex",G(V("slot"),"/sourceIndex")),("observation", At(V("sources"), V("sourceIndex"))),
        ("placement",G(V("slot"),"/placement")),
        ("choices", choices),
        ("selectedPeriods",Obj(Map(V("choices"),List(G(V("item"),"/driver"),G(V("item"),"/choice/period"))))),
        ("sourceTimes",T(placed,Map(V("times"),_rational(V("item"),offset=G(placement,"/sourceTimeShift"))),V("times"))),
        ("correspondence", call("correspondence", V("artwork"), V("observation"), V("sourceIndex"), V("receiver"))),
        ("correspondencePin",exact_correspondence),("receiverQ",exact_q),
        ("called", invocation), ("sampled", G(V("called"), "/result"))],
        Require(Both(Q("eq", G(V("sampled"), "/source"), actual_pin),
            Q("eq", G(V("sampled"), "/state"), C("native-sampled-fields")),
            Q("eq", G(V("sampled"), "/clock/times"), V("sourceTimes")),receiver_bound,
            T(placed,placement_source_check,C(True))),
            R(source=G(V("observation"), "/source"), pin=G(V("observation"), "/pin"), invocation=V("called"),
                correspondence=V("correspondence"), choices=V("choices"),placement=placement,
                sourceIndex=V("sourceIndex"),sampleCallIndex=V("sampleCallIndex"),
                fields=Map(G(V("sampled"), "/fields"), Merge(T(placed,
                    T(rephase_force(V("field")),Call("artwork.placeForce.project",V("field"),placement,V("times")),
                        T(rephase_soft(V("field")),Call("artwork.placeSoft.project",V("field"),placement,V("times")),
                            Call("artwork.place.project-field",V("field"),placement,V("times")))),V("field")), R(sourceIndex=V("sourceIndex"),sampleCallIndex=V("sampleCallIndex"),placementId=G(placement,"/clipId",C(None)),
                    mapping=At(G(V("correspondence"), "/bindings"), G(V("field"), "/id")))), "field")),
            "actual-retargeted-Motion-samples-and-complete-artwork-clock"))
    define("clip-call-slots",["admittedPlacements","sources"],_flat(Map(Range(C(0),Len(V("sources"))),L([
        ("selected",Call("artwork.place.for-source",V("admittedPlacements"),V("sourceIndex"))),
    ], T(Q("eq",Len(V("selected")),C(0)),List(R(sourceIndex=V("sourceIndex"),placement=C(None))),
        Map(V("selected"),R(sourceIndex=V("sourceIndex"),placement=V("item"))))),"sourceIndex")))
    define("sample-clock", ["artwork", "receiver", "sources", "requestedDuration", "count","placements"], L([
        ("duration", _rational(V("requestedDuration"))),
        ("clock", Require(Q("gt", V("duration"), C({"numerator": 0, "denominator": 1})), C(True), "positive-artwork-playback-duration")),
        ("count", Require(Both(Q("gt", V("count"), C(0)),
            Q("le", V("count"), C(policy.get("maximumFrames", frames)))), V("count"), "admitted-global-artwork-sample-count")),
        ("delay",_rational(V("duration"),scale=R(numerator=C(1),denominator=V("count")))),
        ("times", Map(Range(C(0), Z("add", V("count"), C(1))), _rational(V("delay"),scale=V("item")))),
        ("admittedPlacements",Call("artwork.place.admit",V("placements"),V("artwork"),V("sources"),V("duration"),V("count"),V("delay"))),
        ("callSlots",call("clip-call-slots",V("admittedPlacements"),V("sources"))),
        ("calls", Map(Range(C(0), Len(V("callSlots"))), samples, "sampleCallIndex")),
        ("fields",_flat(Map(V("calls"),G(V("item"),"/fields")))),
        ("physicalPlacement",Q("gt",Len(Filter(V("admittedPlacements"),Q("in",G(V("item"),"/effectScope"),physical_scopes))),C(0))),
        ("forcePlacement",Both(V("physicalPlacement"),Q("gt",Len(Filter(V("fields"),external_force(V("item")))),C(0)))),
        ("softPlacement",Both(V("physicalPlacement"),Q("gt",Len(Filter(V("fields"),soft_target(V("item")))),C(0)))),
        ("compatible",Require(T(Q("eq",Len(V("admittedPlacements")),C(0)),C(True),
            T(V("physicalPlacement"),_all(V("fields"),Either(external_force(V("item")),soft_target(V("item")))),
                _all(V("fields"),Both(Q("eq",Q("in",G(V("item"),"/effect"),C(["force","soft-trajectory","hard-contact"])),C(False)),
                    Q("eq",G(V("item"),"/nativeDriver/stateLaw",C(None)),C(None)))))),C(True),
            "actual-retargeted-planar-placements-do-not-overlay-untransformed-physical-laws"))],
        Merge(R(duration=V("duration"), times=V("times"), calls=V("calls"),
            fields=V("fields"),placements=V("admittedPlacements"),externalForcePlacement=V("forcePlacement"),
            frameCount=V("count"), duplicatePlaybackEndpoint=C(False),
            clockAuthority=C("exact-selected-duration-and-source-admitted-cycle-counts")),
            T(V("softPlacement"),R(softTrajectoryPlacement=C(True)),R()))))


def _coupled_functions(functions, define, call, policy):
    """One constrained solve over actual overlapping planar controls.

    An attachment/halfspace can join regions from any number of Motion files.
    Additive displacement is explicitly declared by the source. Conflicting
    hard demands remain counterexamples; no ordering of successive warps can
    conceal them. Velocity uses the same active system and true source slope.
    """
    extent = Z("mul", G(V("artwork"), "/pointCount"), C(2))
    dot = lambda left, right: Call("style.dot", left, right)
    unit = lambda index, count: Map(Range(C(0), count), T(Q("eq", V("item"), index), C(1.0), C(0.0)))
    indices = Range(C(0), V("extent"))
    norm = lambda value: Call("style.norm", value)
    point = V("point")
    knots = G(V("driver"), "/weightKnots", C(None))
    intervals = Filter(Range(C(0), Z("sub", Len(V("knots")), C(1))), Both(
        Q("le", At(At(V("knots"), V("item")), C(0)), V("coordinate")),
        Q("ge", At(At(V("knots"), Z("add", V("item"), C(1))), C(0)), V("coordinate"))))
    weight = L([("matches", intervals), ("index", At(Require(Q("gt", Len(V("matches")), C(0)), V("matches"), "actual-native-spatial-weight-domain"), C(0))),
        ("left", At(V("knots"), V("index"))), ("right", At(V("knots"), Z("add", V("index"), C(1))))],
        A("add", At(V("left"), C(1)), A("mul", A("div", A("sub", V("coordinate"), At(V("left"), C(0))),
            A("sub", At(V("right"), C(0)), At(V("left"), C(0)))), A("sub", At(V("right"), C(1)), At(V("left"), C(1))))))
    define("weight", ["driver", "coordinate"], T(Q("eq", knots, C(None)), C(1.0), L([("knots", knots)],
        Require(Both(Q("ge", Len(V("knots")), C(2)), _all(Range(C(0), Z("sub", Len(V("knots")), C(1))),
            Q("gt", At(At(V("knots"), Z("add", V("item"), C(1))), C(0)), At(At(V("knots"), V("item")), C(0))))),
            weight, "ordered-actual-Motion-spatial-weight-knots"))))
    # Coefficients belong to the *retargeted* operative law, not the donor
    # axes. An exact zero component everywhere in a harmonic/cyclic cubic law
    # cannot supply a competing coordinate constraint between sampled knots.
    signed_driver=V("driver")
    exact_zero=lambda value: Q("le",A("abs",value),C(0.))
    harmonic_offset=G(signed_driver,"/offset",C([]))
    terms=G(signed_driver,"/harmonics",C(None))
    controls=G(signed_driver,"/controls",C([]))
    d=V("dimension")
    actual_terms=G({"op":"match","value":terms,"pattern":{"$var":"terms","$type":"array"}},"/matched")
    harmonic=T(actual_terms,Map(Range(C(0),Len(harmonic_offset)),Both(exact_zero(At(harmonic_offset,d)),
        _all(terms,Both(exact_zero(At(G(V("item"),"/sin"),d)),exact_zero(At(G(V("item"),"/cos"),d))))),"dimension"),C([]))
    cubic=T(Q("ge",Len(controls),C(4)),Map(Range(C(0),Len(At(controls,C(0)))),
        _all(controls,exact_zero(At(V("item"),d))),"dimension"),C([]))
    define("signed-inactive-displacement-axes",["driver"],T(Q("eq",G(signed_driver,"/stateLaw",C(None)),C(None)),
        T(Q("eq",G(signed_driver,"/basis",C(None)),C("harmonic")),harmonic,
            T(Q("eq",G(signed_driver,"/basis",C(None)),C("periodic-cubic")),cubic,C([]))),C([])))
    injected_keys=C(["receiverDisjointAxes","zeroSignedDisplacementComponents","receiverJointBlendWeight"])
    keep_original=Q("eq",Q("in",At(V("entry"),C(0)),injected_keys),C(False))
    cleared=Obj(Filter(Entries(V("item")),keep_original,"entry"))
    annotated=Merge(cleared,R(receiverDisjointAxes=C(True),
        zeroSignedDisplacementComponents=T(Q("eq",G(V("item"),"/effect"),C("displacement")),
            Call("artwork.signed-inactive-displacement-axes",G(V("item"),"/nativeDriver")),C([]))))
    admitted_fields=Map(V("fields"),T(Q("eq",V("mode"),C("source")),cleared,annotated))
    define("admit-joint-axis-fields",["fields","mode"],Require(Q("in",V("mode"),C(["source","disjoint-axes"])),
        admitted_fields,"actual-selected-planar-Motion-overlap-policy"))
    blend_first=V("firstWeight")
    clip_index=G(V("item"),"/sourceIndex",C(None))
    resolved_weight=T(Q("eq",clip_index,C(0)),blend_first,A("sub",C(1.),blend_first))
    blended_fields=Map(V("axesAligned"),Require(Q("in",clip_index,C([0,1])),
        Merge(V("item"),R(receiverJointBlendWeight=resolved_weight)),
        "joint-motion-blend-weight-must-belong-to-one-of-two-pinned-clips"))
    define("admit-ordinary-motion-overlap",["fields","mode","firstWeight"],T(Q("eq",V("mode"),C("joint-blend")),
        L([("axesAligned",Call("artwork.admit-joint-axis-fields",V("fields"),C("disjoint-axes")))],
            Require(Both(Q("gt",blend_first,C(0.)),Q("lt",blend_first,C(1.))),
                blended_fields,"joint-Motion-balance-needs-two-positive-independent-source-weights")),
        Call("artwork.admit-joint-axis-fields",V("fields"),V("mode"))))
    native_driver = G(V("field"), "/nativeDriver")
    targets = T(Q("eq", G(native_driver, "/retarget/valueKind"), C("regional-offset")),
        Map(G(V("field"), "/transfer/targetLocators"), Require(Q("eq", G(V("item"), "/kind"), C("point")), G(V("item"), "/index"), "actual-transferred-artwork-point")),
        T(Q("gt", Len(G(V("field"), "/mapping/targetPoints")), C(0)), G(V("field"), "/mapping/targetPoints"),
            Range(C(0), Len(G(V("region"), "/points")))))
    component = lambda field: T(Q("eq", Len(G(V("sample"), "/" + field)), C(2)), At(G(V("sample"), "/" + field), V("axis")),
        Require(Q("eq", Len(G(V("sample"), "/" + field)), Z("mul", Len(V("targets")), C(2))),
            At(G(V("sample"), "/" + field), Z("add", Z("mul", V("targetIndex"), C(2)), V("axis"))), "actual-planar-Motion-sample-extent"))
    inactive=G(V("field"),"/zeroSignedDisplacementComponents",C([]))
    axis=V("axis")
    mask_index=T(Q("eq",Len(inactive),C(2)),axis,Z("add",Z("mul",V("targetIndex"),C(2)),axis))
    proven_inactive=T(Both(Q("eq",Len(inactive),Len(G(V("sample"),"/value"))),
        Either(Q("eq",Len(inactive),C(2)),Q("eq",Len(inactive),Z("mul",Len(V("targets")),C(2))))),
        At(inactive,mask_index),C(False))
    check_inactive=L([("proved",proven_inactive)],Require(T(V("proved"),Both(
        exact_zero(At(V("position"),axis)),exact_zero(At(V("velocity"),axis))),C(True)),
        Either(exact_zero(V("weight")),V("proved")),"actual-signed-zero-kinematic-axis-must-agree-with-position-and-velocity"))
    goal = L([("target", At(V("targets"), V("targetIndex"))), ("point", At(G(V("region"), "/points"), V("target"))),
        ("weight", call("weight", native_driver, G(point, "/coordinate"))),
        ("position", Map(C([0, 1]), component("value"), "axis")), ("velocity", Map(C([0, 1]), component("derivative"), "axis"))],
        R(point=Z("add", G(V("region"), "/pointOffset"), V("target")), effect=G(V("field"), "/effect"),
            value=T(Q("eq", G(V("field"), "/effect"), C("displacement")), Call("style.scale", V("position"), V("weight")), V("position")),
            velocity=T(Q("eq", G(V("field"), "/effect"), C("displacement")), Call("style.scale", V("velocity"), V("weight")), V("velocity")),
            combination=G(native_driver, "/composition", C("exclusive")),
            inactiveReceiverAxes=T(Both(G(V("field"),"/receiverDisjointAxes",C(False)),
                Q("eq",G(V("field"),"/effect"),C("displacement"))),Map(C([0,1]),check_inactive,"axis"),C([False,False])),
            receiverJointBlendWeight=G(V("field"),"/receiverJointBlendWeight",C(None)),
            clipSourceIndex=G(V("field"),"/sourceIndex",C(None)),
            objectiveWeight=T(Q("eq", G(V("field"), "/effect"), C("soft-trajectory")), G(native_driver, "/stiffness"), C(policy["goalWeight"])),
            source=Merge(R(pin=G(V("field"), "/source"), driver=G(V("field"), "/id")),
                T(Q("eq",G(V("field"),"/placementId",C(None)),C(None)),R(),
                    R(placementId=G(V("field"),"/placementId"),sampleCallIndex=G(V("field"),"/sampleCallIndex")))),
            binding=G(V("field"), "/mapping")))
    define("goals", ["artwork", "fields", "sampleIndex"], _flat(Map(Filter(V("fields"), Q("in", G(V("item"), "/effect"),
        C(["displacement", "soft-trajectory", "hard-contact"]))), L([
            ("region", call("region", V("artwork"), G(V("field"), "/mapping/region"))),
            ("sample", At(G(V("field"), "/samples"), V("sampleIndex"))), ("targets", targets)],
            Require(Both(Q("eq", G(V("field"), "/units"), C("px")), Q("eq", G(V("field"), "/frame"), G(V("artwork"), "/frame")),
                Q("eq", Len({"op": "unique", "value": V("targets")}), Len(V("targets"))), Q("gt", Len(V("targets")), C(0))),
                Map(Range(C(0), Len(V("targets"))), goal, "targetIndex"), "actual-planar-native-motion-unit-frame-and-targets")), "field")))
    participants = L([("region", call("region", V("artwork"), G(V("participant"), "/region")))],
        Map(G(V("participant"), "/points"), Require(Both(Q("ge", G(V("item"), "/point"), C(0)),
            Q("lt", G(V("item"), "/point"), Len(G(V("region"), "/points")))),
            R(point=Z("add", G(V("region"), "/pointOffset"), G(V("item"), "/point")), weight=G(V("item"), "/weight")), "actual-contact-native-point-index")))
    define("participant", ["artwork", "participant"], participants)
    coefficients = Map(indices, _sum(Map(V("left"), T(Q("eq", V("coordinate"), Z("add", Z("mul", G(V("item"), "/point"), C(2)), V("axis"))),
        G(V("item"), "/weight"), C(0.0)))), "coordinate")
    define("coefficients", ["left", "axis", "extent"], coefficients)
    contact_rows = L([("left", call("participant", V("artwork"), G(V("contact"), "/left"))),
        ("right", T(Q("eq", G(V("contact"), "/right"), C(None)), C([]), call("participant", V("artwork"), G(V("contact"), "/right")))),
        ("axes", Map(C([0, 1]), Call("style.sub", call("coefficients", V("left"), V("axis"), V("extent")),
            call("coefficients", V("right"), V("axis"), V("extent"))), "axis"))],
        T(Q("eq", G(V("contact"), "/kind"), C("attachment")), Map(C([0, 1]),
            R(coefficients=At(V("axes"), V("axis")), right=At(G(V("contact"), "/offset"), V("axis")), velocity=C(0.0),
                kind=C("equal"), source=R(contact=G(V("contact"), "/id"), axis=V("axis"))), "axis"),
            Require(Both(Q("eq", G(V("contact"), "/kind"), C("halfspace")), Q("gt", norm(G(V("contact"), "/normal")), C(0.0))),
                List(R(coefficients=Map(indices, _sum(Map(C([0, 1]), A("mul", At(G(V("contact"), "/normal"), V("axis")),
                    At(At(V("axes"), V("axis")), V("coordinate"))), "axis")), "coordinate"),
                    right=dot(G(V("contact"), "/normal"), G(V("contact"), "/offset")), velocity=C(0.0), kind=C("halfspace"),
                    source=R(contact=G(V("contact"), "/id")))), "actual-directed-planar-contact")))
    anchors = _flat(Map(G(V("artwork"), "/regions"), _flat(Map(G(V("region"), "/anchors"), Map(C([0, 1]),
        R(coefficients=unit(Z("add", Z("mul", Z("add", G(V("region"), "/pointOffset"), V("point")), C(2)), V("axis")), V("extent")),
            right=At(G(At(G(V("region"), "/points"), V("point")), "/position"), V("axis")), velocity=C(0.0), kind=C("equal"),
            source=R(region=G(V("region"), "/id"), anchor=V("point"), axis=V("axis"))), "axis"), "point")), "region"))
    hard_goals = _flat(Map(Filter(V("goals"), Q("eq", G(V("item"), "/effect"), C("hard-contact"))), Map(C([0, 1]),
        R(coefficients=unit(Z("add", Z("mul", G(V("goal"), "/point"), C(2)), V("axis")), V("extent")),
            right=At(G(V("goal"), "/value"), V("axis")), velocity=At(G(V("goal"), "/velocity"), V("axis")),
            kind=C("equal"), source=G(V("goal"), "/source")), "axis"), "goal"))
    define("constraints", ["artwork", "goals"], L([("extent", extent)], Map(Concat(anchors,
        _flat(Map(G(V("artwork"), "/contacts"), contact_rows, "contact")), hard_goals),
        Merge(V("item"), R(id={"op": "digest", "domain": "owned-artwork-contact/v1", "value": V("item")})))))

    _qp_functions(functions, define, call, policy)
    _continuous_contact_functions(functions, define, call, policy)
    coordinate_goals = Filter(V("goals"), Both(Q("eq", G(V("item"), "/point"), Z("div", V("coordinate"), C(2))),
        Q("ne", G(V("item"), "/effect"), C("hard-contact"))))
    addends = Filter(V("members"), Both(Q("eq", G(V("item"), "/effect"), C("displacement")),
        Q("eq",At(G(V("item"),"/inactiveReceiverAxes",C([False,False])),V("axis")),C(False))))
    soft = Filter(V("members"), Q("eq", G(V("item"), "/effect"), C("soft-trajectory")))
    weight_of=lambda row:G(row,"/receiverJointBlendWeight",C(None))
    # A receiver may fit two exclusive goals jointly; it cannot promote
    # them into signed additive laws or erase genuinely hard constraints.
    joint_blend=Both(Q("eq",Len(V("addends")),C(2)),
        Q("eq",Len({"op":"unique","value":Map(V("addends"),G(V("item"),"/clipSourceIndex",C(None)))}),C(2)),
        _all(V("addends"),Both(Q("eq",G(V("item"),"/combination"),C("exclusive")),
            Q("in",G(V("item"),"/clipSourceIndex",C(None)),C([0,1])),
            T(Q("ne",weight_of(V("item")),C(None)),Q("gt",weight_of(V("item")),C(0.)),C(False)))))
    def offsets(key):
        slot=At(G(V("item"),"/"+key),V("axis"))
        ordinary=_sum(Map(V("addends"),slot))
        weighted=_sum(Map(V("addends"),A("mul",weight_of(V("item")),slot)))
        total=_sum(Map(V("addends"),weight_of(V("item"))))
        return T(V("jointBlend"),A("div",weighted,total),ordinary)
    objectives = L([("members", coordinate_goals), ("axis", Z("rem", V("coordinate"), C(2))),
        ("addends", addends), ("soft", soft),("jointBlend",joint_blend),
        ("commute", Require(Either(Q("le", Len(V("addends")), C(1)),V("jointBlend"),
            _all(V("addends"), Q("eq", G(V("item"), "/combination"), C("additive")))), C(True), "overlapping-planar-displacements-need-actual-source-commutativity-or-two-approved-joint-goals")),
        ("baseWeight", T(Q("gt", Len(V("addends")), C(0)), C(policy["goalWeight"]), T(Q("gt", Len(V("soft")), C(0)), C(0.0), C(1.0)))),
        ("weight", A("add", V("baseWeight"), _sum(Map(V("soft"), G(V("item"), "/objectiveWeight")))))],
        Require(Q("gt", V("weight"), C(0.0)), R(weight=V("weight"),twoSourceJointBlend=V("jointBlend"),
            right=A("add", A("mul", V("baseWeight"), A("add", At(V("rest"), V("coordinate")), offsets("value"))),
                _sum(Map(V("soft"), A("mul", G(V("item"), "/objectiveWeight"), At(G(V("item"), "/value"), V("axis")))))),
            velocity=A("add", A("mul", V("baseWeight"), offsets("velocity")),
                _sum(Map(V("soft"), A("mul", G(V("item"), "/objectiveWeight"), At(G(V("item"), "/velocity"), V("axis"))))))),
            "positive-actual-artwork-objective-metric"))
    target_goals = Map(Filter(V("targets"), Q("eq", G(V("item"), "/frame"), V("sampleIndex"))),
        R(point=G(V("item"), "/globalPoint"), effect=C("soft-trajectory"), value=G(V("item"), "/position"),
            velocity=G(V("item"), "/velocity"), objectiveWeight=G(V("item"), "/weight"),
            source=R(kind=C("scoped-owner-correction"), region=G(V("item"), "/region"))))
    define("frame-with-targets", ["artwork", "fields", "sampleIndex", "targets"], L([("extent", extent), ("rest", _flat(call("rest", V("artwork")))),
        ("goals", Concat(call("goals", V("artwork"), V("fields"), V("sampleIndex")), target_goals)),
        ("constraints", call("constraints", V("artwork"), V("goals"))), ("objectives", Map(indices, objectives, "coordinate")),
        ("solution", call("qp", V("objectives"), V("constraints")))],
        Merge(V("solution"), R(goals=V("goals"), constraints=V("constraints"),
            points=Map(Range(C(0), G(V("artwork"), "/pointCount")), Map(C([0, 1]),
                At(G(V("solution"), "/coordinates"), Z("add", Z("mul", V("point"), C(2)), V("axis"))), "axis"), "point"),
            receiverBlendedCoordinates=Filter(indices,G(At(V("objectives"),V("item")),"/twoSourceJointBlend")),
            interpretation=C("actual-joint-native-2d-solve")))))
    valid_vector = lambda name: Both(Q("eq", Len(G(V("target"), "/"+name)), C(2)),
        _all(G(V("target"), "/"+name), G({"op":"match","value":V("item"),"pattern":{"$var":"scalar","$type":"number"}},"/matched")))
    target = L([("region", call("region", V("artwork"), G(V("target"), "/region"))),
        ("local", G(V("target"), "/point")), ("frameIndex", G(V("target"), "/frame")),
        ("position", G(V("target"), "/position")), ("velocity", G(V("target"), "/velocity"))],
        Require(Both(valid_vector("position"), valid_vector("velocity"),
            Q("ge", V("local"), C(0)), Q("lt", V("local"), Len(G(V("region"), "/points"))),
            Q("eq", Z("rem", V("local"), C(1)), C(0)),Q("eq", Z("rem", V("frameIndex"), C(1)), C(0)),
            Q("gt", V("frameIndex"), G(V("edit"), "/firstFrame")), Q("lt", V("frameIndex"), G(V("edit"), "/lastFrameExclusive")),
            Q("le", norm(Call("style.sub",V("position"),G(At(G(V("region"),"/points"),V("local")),"/position"))),
                C(policy["maximumDisplacement"])),
            Q("gt", G(V("target"), "/weight"), C(0.0)),Q("le", G(V("target"), "/weight"), C(policy["goalWeight"]))),
            Merge(V("target"), R(globalPoint=Z("add", G(V("region"), "/pointOffset"), V("local")))),
            "bounded-interior-planar-correction-target-in-native-pixel-frame"))
    define("admit-targets", ["artwork", "sampled", "controls", "edit"], T(Q("eq", Len(V("controls")), C(0)), C([]), L([
        ("domain", Require(Both(Q("ge", G(V("edit"), "/firstFrame"), C(0)),
            Q("le",G(V("edit"), "/lastFrameExclusive"),G(V("sampled"), "/frameCount")),
            Q("le",Len(V("controls")),Z("mul",G(V("artwork"), "/pointCount"),G(V("sampled"), "/frameCount")))),
            C(True),"actual-kinematic-target-clock-and-cardinality")),
        ("targets",Map(V("controls"), target, "target"))],
        Require(Q("eq",Len({"op":"unique","value":Map(V("targets"),R(frame=G(V("item"),"/frame"),point=G(V("item"),"/globalPoint")))}),
            Len(V("targets"))),V("targets"),"one-owner-goal-per-native-point-and-sample"))))
    target_key = lambda value: R(frame=G(value,"/frame"),point=G(value,"/globalPoint"))
    define("merge-targets", ["prior", "updates"], L([
        ("keys",Map(V("updates"),target_key(V("item"))))],
        Concat(Filter(V("prior"),Q("eq",Q("in",target_key(V("item")),V("keys")),C(False))),V("updates"))))
    define("correction-targets", ["artwork", "sampled", "controls", "edit", "priorControls"], L([
        ("newTargets", call("admit-targets", V("artwork"), V("sampled"), V("controls"), V("edit"))),
        ("priorTargets",call("admit-targets", V("artwork"), V("sampled"), V("priorControls"),
            R(firstFrame=C(0),lastFrameExclusive=G(V("sampled"),"/frameCount")))),
    ],call("merge-targets",V("priorTargets"),V("newTargets"))))
    define("solve", ["artwork", "sampled"], call("solve-with-targets", V("artwork"), V("sampled"), C([]), C(None), C([])))
    define("solve-with-targets", ["artwork", "sampled", "controls", "edit", "priorControls"], L([
        ("physical", Filter(G(V("sampled"), "/fields"), Either(Q("in", G(V("item"), "/effect"), C(["force", "soft-trajectory"])),
            Q("ne", G(V("item"), "/nativeDriver/stateLaw", C(None)), C(None))))),
        ("physicalScope", Require(Q("eq", Len(V("physical")), C(0)), C(True), "state-dependent-artwork-fields-require-the-actual-coupled-mechanical-path")),
        ("targets",call("correction-targets", V("artwork"), V("sampled"),V("controls"),V("edit"),V("priorControls"))),
        ("frames", Map(Range(C(0), Len(G(V("sampled"), "/times"))), call("frame-with-targets", V("artwork"), G(V("sampled"), "/fields"),
            V("sampleIndex"), V("targets")), "sampleIndex")),
    ],call("finish-frames",V("artwork"),V("sampled"),V("frames"),V("targets"))))
    authored_goal=Q("eq",G(V("item"),"/source/pin/kind",C(None)),C("receiver-owned-authored-planar-action"))
    owner_points=Filter(G(V("frame"),"/goals"),authored_goal)
    goal_points={"op":"unique","value":Map(owner_points,G(V("item"),"/point"))}
    def actual_delta(point,axis):
        members=Filter(owner_points,Q("eq",G(V("item"),"/point"),point))
        requested=_sum(Map(members,At(G(V("item"),"/value"),axis)))
        displayed=A("sub",At(At(G(V("frame"),"/points"),point),axis),At(At(V("rest"),point),axis))
        return A("abs",A("sub",displayed,requested))
    per_point=Fold(goal_points,C(0.),A("max",V("acc"),actual_delta(V("point"),C(0)),actual_delta(V("point"),C(1))),"point")
    define("observe-authored-goal",["frames","rest","continuous"],R(
        maximumConstrainedPixelDifference=Fold(Map(V("frames"),per_point,"frame"),C(0.),A("max",V("acc"),V("item"))),
        constraintsPreserved=Both(G(V("continuous"),"/passed"),
            _all(V("frames"),G(V("item"),"/converged"))),
        observation=C("actual-solved-coordinate-minus-unconstrained-authored-goal"),
        estimatesPhysicalParameters=C(False)))
    define("finish-frames",["artwork","sampled","frames","targets"],L([
        ("extent",Require(Both(Q("gt",Len(V("frames")),C(1)),Q("eq",Len(V("frames")),Len(G(V("sampled"),"/times")))),
            C(True),"actual-global-planar-solved-frame-and-clock-coverage")),
        ("continuous", call("continuous-contacts", V("artwork"), V("frames"), G(V("sampled"), "/times"))),
        ("first", At(V("frames"), C(0))), ("last", At(V("frames"), Z("sub", Len(V("frames")), C(1)))),
        ("positionError", norm(Call("style.sub", G(V("first"), "/coordinates"), G(V("last"), "/coordinates")))),
        ("velocityError", norm(Call("style.sub", G(V("first"), "/velocity"), G(V("last"), "/velocity")))),
        ("closedSeam",Both(Q("le",V("positionError"),C(policy["seamTolerance"])),Q("le",V("velocityError"),C(policy["seamTolerance"])))),
        ("authoredHinges",T(Q("eq",G(V("sampled"),"/authoredPlayback",C(None)),C(None)),R(passed=C(True),hinges=C([])),
            Call("artwork.free.observe-hinges",V("artwork"),V("sampled"),V("frames")))),
        ("authoredOpen",Both(Q("eq",Len(G(V("sampled"),"/calls")),C(0)),
            Q("eq",G(V("sampled"),"/authoredPlayback/schema",C(None)),C("asterion.native-e04-owner-action-timeline/1")),
            Q("eq",G(V("sampled"),"/authoredPlayback/proposedClosedEnd",C(True)),C(False))))],
        R(frames=V("frames"), kinematicControls=V("targets"), positionSeam=V("positionError"), velocitySeam=V("velocityError"),
            sourceClosedSeam=V("closedSeam"),authoredOpenPath=V("authoredOpen"),authoredHingeObservation=V("authoredHinges"),
            converged=Both(_all(V("frames"), G(V("item"), "/converged")), G(V("continuous"), "/passed"),G(V("authoredHinges"),"/passed"),
                Either(V("closedSeam"),V("authoredOpen"))),
            sourceClock=G(V("sampled"), "/times"), endpointIsObservation=C(True), continuousContacts=V("continuous"),
            authoredGoalObservation=T(Q("eq",G(V("sampled"),"/authoredPlayback",C(None)),C(None)),C(None),
                call("observe-authored-goal",V("frames"),call("rest",V("artwork")),V("continuous"))),
            trajectory=C("cubic-hermite-from-actual-solved-native-positions-and-velocities"),
            sourceLawBetweenFrameFidelity=T(Q("eq",G(V("sampled"),"/authoredPlayback",C(None)),C(None)),
                C("requires-independent-Motion-obligation-check"),C("owner-action-cubic-clock; actual constrained solve and retained contact proof")),
            physicalModelInferred=C(False), empiricalAcceptance=C("required"))))


def _continuous_contact_functions(functions, define, call, policy):
    """Evaluate every extremum of the actual retained planar contact path."""
    dot = lambda left, right: Call("style.dot", left, right)
    value = A("add", G(V("curve"), "/d"), A("mul", V("u"), A("add", G(V("curve"), "/c"),
        A("mul", V("u"), A("add", G(V("curve"), "/b"), A("mul", V("u"), G(V("curve"), "/a")))))))
    define("polynomial", ["curve", "u"], value)
    roots = T(Q("eq", V("a"), C(0.0)), T(Q("eq", V("b"), C(0.0)), C([]), List(A("div", A("neg", V("c")), V("b")))),
        L([("discriminant", A("sub", A("mul", V("b"), V("b")), A("mul", C(4.0), V("a"), V("c"))))],
            T(Q("lt", V("discriminant"), C(0.0)), C([]), Map(C([-1.0, 1.0]),
                A("div", A("add", A("neg", V("b")), A("mul", V("item"), A("sqrt", V("discriminant")))), A("mul", C(2.0), V("a")))))))
    define("extrema", ["curve"], L([("a", A("mul", C(3.0), G(V("curve"), "/a"))),
        ("b", A("mul", C(2.0), G(V("curve"), "/b"))), ("c", G(V("curve"), "/c")), ("roots", roots)],
        Concat(C([0.0, 1.0]), Filter(V("roots"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0)))))))
    coefficient = G(V("row"), "/coefficients")
    curve = L([("x0", A("sub", dot(coefficient, G(V("left"), "/coordinates")), G(V("row"), "/right"))),
        ("x1", A("sub", dot(coefficient, G(V("right"), "/coordinates")), G(V("row"), "/right"))),
        ("v0", dot(coefficient, G(V("left"), "/velocity"))), ("v1", dot(coefficient, G(V("right"), "/velocity")))],
        R(a=A("add", A("mul", C(2.0), A("sub", V("x0"), V("x1"))), A("mul", V("dt"), A("add", V("v0"), V("v1")))),
            b=A("sub", A("mul", C(3.0), A("sub", V("x1"), V("x0"))), A("mul", V("dt"), A("add", A("mul", C(2.0), V("v0")), V("v1")))) ,
            c=A("mul", V("dt"), V("v0")), d=V("x0")))
    checked = L([("curve", curve), ("extrema", call("extrema", V("curve"))),
        ("values", Map(V("extrema"), call("polynomial", V("curve"), V("item"))))],
        R(source=G(V("row"), "/source"), kind=G(V("row"), "/kind"), coefficients=V("curve"), extrema=V("extrema"), values=V("values"),
            passed=_all(V("values"), T(Q("eq", G(V("row"), "/kind"), C("equal")),
                Q("le", A("abs", V("item")), C(policy["contactTolerance"])), Q("ge", V("item"), C(-policy["contactTolerance"]))))))
    rows = Filter(G(V("left"), "/constraints"), Either(Q("ne", G(V("item"), "/source/contact", C(None)), C(None)),
        Q("ne", G(V("item"), "/source/anchor", C(None)), C(None))))
    interval = L([("left", At(V("frames"), V("index"))), ("right", At(V("frames"), Z("add", V("index"), C(1)))),
        ("start", At(V("times"), V("index"))), ("end", At(V("times"), Z("add", V("index"), C(1)))),
        ("dt", _rational(V("end"), offset=_rational(V("start"), scale=C(-1)), floating=True)), ("rows", rows),
        ("obligations", Map(V("rows"), checked, "row"))],
        R(start=V("start"), end=V("end"), obligations=V("obligations"), passed=_all(V("obligations"), G(V("item"), "/passed"))))
    define("continuous-contacts", ["artwork", "frames", "times"], L([
        ("intervals", Map(Range(C(0), Z("sub", Len(V("frames")), C(1))), interval, "index"))],
        R(intervals=V("intervals"), passed=_all(V("intervals"), G(V("item"), "/passed")),
            comparison=C("actual-cubic-path-polynomial-extrema-including-interior"), tolerance=C(policy["contactTolerance"]),
            scope=C("all-source-static-artwork-attachments-and-directed-contacts"),
            sampledPredicateSubstitution=C(False), physicalModelValidity=C("not-established-by-planar-contact-algebra"))))


def _qp_functions(functions, define, call, policy):
    dot = lambda left, right: Call("style.dot", left, right)
    norm = lambda value: Call("style.norm", value)
    orthogonal = Fold(G(V("basis"), "/vectors"), V("residual"), Call("style.sub", V("acc"),
        Call("style.scale", V("item"), dot(V("item"), V("acc")))))
    independent = Fold(V("rows"), R(rows=C([]), vectors=C([])), L([("basis", V("acc")),
        ("residual", G(V("row"), "/coefficients")), ("residual", orthogonal), ("residual", orthogonal),
        ("length", norm(V("residual"))), ("original", norm(G(V("row"), "/coefficients")))],
        T(Q("gt", V("length"), A("mul", C(policy["rankTolerance"]), V("original"))),
            R(rows=Concat(G(V("basis"), "/rows"), List(V("row"))), vectors=Concat(G(V("basis"), "/vectors"),
                List(Call("style.scale", V("residual"), A("div", C(1.0), V("length")))))), V("basis"))), "row")
    define("independent-constraints", ["rows"], G(independent, "/rows"))
    n = Len(V("objectives"))
    matrix = Concat(Map(Range(C(0), n), Concat(Map(Range(C(0), n),
        T(Q("eq", V("row"), V("column")), G(At(V("objectives"), V("row")), "/weight"), C(0.0)), "column"),
        Map(V("basis"), A("neg", At(G(V("item"), "/coefficients"), V("row"))))), "row"),
        Map(V("basis"), Concat(G(V("item"), "/coefficients"), Map(V("basis"), C(0.0)))))
    right = Concat(Map(V("objectives"), List(G(V("item"), "/right"), G(V("item"), "/velocity"))),
        Map(V("basis"), List(G(V("item"), "/right"), G(V("item"), "/velocity"))))
    residuals = Map(V("constraints"), L([("residual", A("sub", dot(G(V("row"), "/coefficients"), V("coordinates")), G(V("row"), "/right")))],
        R(id=G(V("row"), "/id"), kind=G(V("row"), "/kind"), residual=V("residual"),
            failed=T(Q("eq", G(V("row"), "/kind"), C("equal")), Q("gt", A("abs", V("residual")), C(policy["contactTolerance"])),
                Q("lt", V("residual"), C(-policy["contactTolerance"]))), source=G(V("row"), "/source"))), "row")
    one = L([
        ("rows", Filter(V("constraints"), Either(Q("eq", G(V("item"), "/kind"), C("equal")), Q("in", G(V("item"), "/id"), G(V("state"), "/active"))))),
        ("basis", call("independent-constraints", V("rows"))),
        ("solution", {"op": "linear.solve", "matrix": matrix, "right": right, "pivotTolerance": policy["pivotTolerance"]}),
        ("coordinates", Map(Range(C(0), n), At(At(V("solution"), V("item")), C(0)))),
        ("velocity", Map(Range(C(0), n), At(At(V("solution"), V("item")), C(1)))),
        ("residuals", residuals),
        ("failedEqual", Filter(V("residuals"), Both(Q("eq", G(V("item"), "/kind"), C("equal")), G(V("item"), "/failed")))),
        ("violations", Filter(V("residuals"), Both(Q("eq", G(V("item"), "/kind"), C("halfspace")), G(V("item"), "/failed")))),
        ("negative", Map(Filter(Range(C(0), Len(V("basis"))), Both(Q("eq", G(At(V("basis"), V("item")), "/kind"), C("halfspace")),
            Q("lt", At(At(V("solution"), Z("add", n, V("item"))), C(0)), C(-policy["contactTolerance"])))),
            G(At(V("basis"), V("item")), "/id"))),
        ("active", T(Q("gt", Len(V("negative")), C(0)), Filter(G(V("state"), "/active"), {"op": "not", "value": Q("in", V("item"), V("negative"))}),
            {"op": "unique", "value": Concat(G(V("state"), "/active"), Map(V("violations"), G(V("item"), "/id")))})),
        ("done", Either(Q("gt", Len(V("failedEqual")), C(0)), Both(Q("eq", Len(V("violations")), C(0)), Q("eq", Len(V("negative")), C(0))),
            Q("eq", V("active"), G(V("state"), "/active"))))],
        R(active=V("active"), done=V("done"), converged=Both(Q("eq", Len(V("failedEqual")), C(0)), Q("eq", Len(V("violations")), C(0)),
            Q("eq", Len(V("negative")), C(0))), coordinates=V("coordinates"), velocity=V("velocity"),
            residuals=V("residuals"), basis=V("basis"),
            trace=Concat(G(V("state"), "/trace"), List(R(active=V("active"), residuals=V("residuals"), rejectedMultipliers=V("negative"))))))
    define("qp", ["objectives", "constraints"], L([("iterations", {"op": "iterate", "stateName": "state", "indexName": "iteration",
        "initial": R(active=C([]), done=C(False), converged=C(False), coordinates=C([]), velocity=C([]), residuals=C([]), basis=C([]), trace=C([])),
        "condition": {"op": "not", "value": G(V("state"), "/done")}, "body": one,
        "maximum": C(policy["maximumActiveSetSteps"])})],
        Merge(G(V("iterations"), "/state"), R(searchComplete=G(V("iterations"), "/complete"),
            iterations=G(V("iterations"), "/iterations"), allConstraintsRetained=C(True),
            numericalPolicy=C("rank-revealed-native-equality-and-halfspace-active-set")))))


def _appearance_functions(functions, define, call):
    """Apply declared native pigment laws in their actual color domain."""
    define("linear", ["value"], T(Q("le", V("value"), C(0.04045)), A("div", V("value"), C(12.92)),
        A("pow", A("div", A("add", V("value"), C(0.055)), C(1.055)), C(2.4))))
    define("srgb", ["value"], T(Q("le", V("value"), C(0.0031308)), A("mul", V("value"), C(12.92)),
        A("sub", A("mul", C(1.055), A("pow", V("value"), C(1 / 2.4))), C(0.055))))
    value = T(Q("eq", G(V("law"), "/operator"), C("add")), A("add", V("channel"), V("amount")),
        Require(Q("eq", G(V("law"), "/operator"), C("multiply")), A("mul", V("channel"), V("amount")), "actual-native-pigment-operator"))
    bounded = T(Q("eq", G(V("law"), "/boundary"), C("clamp")), A("max", C(0.0), A("min", C(1.0), V("value"))),
        Require(Both(Q("eq", G(V("law"), "/boundary"), C("reject")), Q("ge", V("value"), C(0.0)), Q("le", V("value"), C(1.0))),
            V("value"), "source-declared-pigment-output-domain"))
    channel = L([("channel", A("div", A("add", At(V("pixels"), V("axis")), C(1.0)), C(2.0))),
        ("channel", T(Q("eq", G(V("law"), "/units"), C("linear-rgb")), call("linear", V("channel")), V("channel"))),
        ("amount", At(G(V("law"), "/value"), T(Q("eq", Len(G(V("law"), "/value")), C(1)), C(0), V("axis")))),
        ("value", value), ("value", bounded),
        ("value", T(Q("eq", G(V("law"), "/units"), C("linear-rgb")), call("srgb", V("value")), V("value")))],
        A("sub", A("mul", V("value"), C(2.0)), C(1.0)))
    define("pigment-law", ["pixels", "law"], Require(Both(Q("in", G(V("law"), "/units"), C(["linear-rgb", "srgb-unit"])),
        Q("in", Len(G(V("law"), "/value")), C([1, 3]))), Map(Range(C(0), Len(V("pixels"))),
            T(Q("eq", V("axis"), C(3)), At(V("pixels"), V("axis")), channel), "axis"), "actual-native-pigment-color-scope"))
    combined = Map(C([0, 1, 2]), Fold(V("laws"), T(Q("eq", G(V("first"), "/operator"), C("add")), C(0.0), C(1.0)),
        L([("value", Require(Q("in", Len(G(V("item"), "/value")), C([1, 3])),
            At(G(V("item"), "/value"), T(Q("eq", Len(G(V("item"), "/value")), C(1)), C(0), V("axis"))), "actual-pigment-composition-extent"))],
            T(Q("eq", G(V("first"), "/operator"), C("add")), A("add", V("acc"), V("value")), A("mul", V("acc"), V("value"))))), "axis")
    define("pigment", ["pixels", "laws"], T(Q("eq", Len(V("laws")), C(0)), V("pixels"),
        Require(Either(Q("eq", Len(V("laws")), C(1)),
            Both(Q("eq", Len({"op": "unique", "value": Map(V("laws"), R(units=G(V("item"), "/units"), operator=G(V("item"), "/operator"),
                boundary=G(V("item"), "/boundary")))}), C(1)),
                _all(V("laws"), T(Q("eq", G(V("item"), "/operator"), C("add")), Q("eq", G(V("item"), "/composition"), C("additive")),
                    Q("eq", G(V("item"), "/composition"), C("multiplicative")))))),
            L([("first", At(V("laws"), C(0)))], call("pigment-law", V("pixels"), Merge(V("first"), R(value=combined)))),
            "compatible-source-declared-pigment-composition")))


def _raster_functions(functions, define, call, plan, policy, *, local_native=None):
    height, width = plan["extent"][-2:]
    count = height * width
    frames = plan["extent"][0]
    channels = plan["artwork_profile"]["channels"]
    if channels not in (3, 4):
        raise OwnedFault("invalid_resource_profile", "Native artwork consumes actual RGB or RGBA source pixels")
    xy = List(Z("rem", V("pixel"), C(width)), Z("div", V("pixel"), C(width)))
    selected_fields = lambda effect: Filter(V("fields"), Both(Q("eq", G(V("item"), "/mapping/region"), G(V("region"), "/id")),
        Q("eq", G(V("item"), "/effect"), C(effect))))
    opacity = L([("members", selected_fields("opacity"))], Require(Either(Q("le", Len(V("members")), C(1)),
        _all(V("members"), Q("eq", G(V("item"), "/nativeDriver/composition", C(None)), C("multiplicative")))),
        Fold(V("members"), G(V("region"), "/opacity"), L([("sample", At(G(V("item"), "/samples"), V("sampleIndex")))],
            Require(Both(Q("eq", Len(G(V("sample"), "/value")), C(1)), Q("ge", At(G(V("sample"), "/value"), C(0)), C(0.0)),
                Q("le", At(G(V("sample"), "/value"), C(0)), C(1.0))), A("mul", V("acc"), At(G(V("sample"), "/value"), C(0))),
                "actual-native-opacity-field-range"))), "overlapping-opacity-needs-declared-native-composition"))
    flow = L([("members", selected_fields("flow"))], Require(Either(Q("le", Len(V("members")), C(1)),
        _all(V("members"), Q("eq", G(V("item"), "/nativeDriver/composition", C(None)), C("additive")))),
        Fold(V("members"), C([0.0, 0.0]), Require(Both(Q("eq", G(V("item"), "/units"), C("px")),
            Q("eq", Len(G(At(G(V("item"), "/samples"), V("sampleIndex")), "/value")), C(2))),
            Call("style.add", V("acc"), G(At(G(V("item"), "/samples"), V("sampleIndex")), "/value")), "actual-image-native-flow-unit-and-extent")),
        "overlapping-flow-needs-declared-native-composition"))
    pigment = Map(selected_fields("pigment"), R(value=G(At(G(V("item"), "/samples"), V("sampleIndex")), "/value"),
        units=G(V("item"), "/units"), operator=G(V("item"), "/nativeDriver/appearanceOperator"),
        boundary=G(V("item"), "/nativeDriver/appearanceBoundary"), composition=G(V("item"), "/nativeDriver/composition", C("exclusive")),
        source=G(V("item"), "/source"), driver=G(V("item"), "/id")))
    cells = _flat(Map(G(V("artwork"), "/regions"), L([("opacity", opacity), ("flow", flow), ("pigment", pigment)],
        Map(G(V("region"), "/faces"), L([
            ("original", Map(V("face"), G(At(G(V("region"), "/points"), V("item")), "/position"))),
            ("points", Map(V("face"), At(V("positions"), Z("add", G(V("region"), "/pointOffset"), V("item")))))],
            Require(Both(Q("gt", A("mul", Call("style.area", V("original")), Call("style.area", V("points"))), C(0.0)),
                Q("gt", A("abs", Call("style.area", V("points"))), C(policy["minimumArea"]))),
                R(region=G(V("region"), "/id"), role=G(V("region"), "/role"), points=V("points"), original=V("original"),
                    opacity=V("opacity"), flow=V("flow"), pigment=V("pigment"), layer=G(V("region"), "/layer"), face=V("face")),
                "planar-deformation-preserves-actual-sampling-cell-orientation")), "face")), "region"))
    define("cells", ["artwork", "positions", "fields", "sampleIndex"], cells)
    weights = {"op": "geometry.planar-ray-weights", "points": G(V("cell"), "/points"), "point": V("point")}
    hits = Filter(Map(V("cells"), L([("weights", weights)],
        R(cell=V("cell"), weights=V("weights"), contains=Q("ne", V("weights"), C(None)))), "cell"), G(V("item"), "/contains"))
    # Resolve every intersected depth, including those hidden by a nearer
    # surface. A top-only fold made ambiguity depend on cell enumeration.
    define("hit-list", ["cells", "point"], hits)
    # The material-policy raster must not arbitrarily select the first
    # incident facet. Distinct projected facets may share a seam only if
    # their actual affine material addresses on that ray agree exactly.
    a, z = V("first"), V("second")
    same_fields = lambda *fields: Both(*(Q("eq", G(a, "/" + field), G(z, "/" + field)) for field in fields))
    identical_map = Both(same_fields("flow"), Either(same_fields("points", "original"),
        Both(Q("eq", G(a, "/points"), G(a, "/original")), Q("eq", G(z, "/points"), G(z, "/original")))))
    define("coherent-layer-chart", ["first", "second", "point"],
        T(same_fields("region", "layer", "opacity", "pigment"),
            T(identical_map, C(True), {"op": "geometry.same-planar-material", "first": a, "second": z, "point": V("point")}),
            C(False)))
    depth_hits = Filter(V("hits"), Q("eq", G(V("item"), "/cell/layer"), V("depth")))
    define("ordered-hits", ["cells", "point"], L([
        ("hits", call("hit-list", V("cells"), V("point"))),
        ("depths", {"op":"unique","order":"numeric","value":Map(V("hits"),G(V("item"),"/cell/layer"))})],
        Map(V("depths"), L([("atDepth", depth_hits), ("first", At(V("atDepth"), C(0)))],
            Require(_all(V("atDepth"), call("coherent-layer-chart", G(V("first"), "/cell"), G(V("item"), "/cell"), V("point"))),
                V("first"), "explicit-owner-order-and-one-material-address-per-layer-and-ray")), "depth")))
    define("visible-hits", ["cells", "point"], Filter(call("ordered-hits", V("cells"), V("point")),
        Q("gt", G(V("item"), "/cell/opacity"), C(0.0))))
    def nearest(ray):
        return T(Q("gt", Len(ray), C(0)), At(ray, Z("sub", Len(ray), C(1))), C(None))
    define("hit", ["cells", "point"], L([("ray", call("visible-hits", V("cells"), V("point")))], nearest(V("ray"))))
    define("pixel", ["pixels", "channel", "x", "y"], At(G(V("pixels"), "/values"),
        Z("add", Z("mul", V("channel"), C(count)), Z("add", Z("mul", V("y"), C(width)), V("x")))))
    # Derive the actual lattice support once per inverse sample. A visible
    # continuous query alone cannot authorize a neighbor hidden by an
    # independently ordered foreground layer.
    tap_point = List(T(Q("eq", At(V("corner"), C(0)), C(0)), V("x0"), V("x1")),
        T(Q("eq", At(V("corner"), C(1)), C(0)), V("y0"), V("y1")))
    tap_weight = A("mul",
        T(Q("eq", At(V("corner"), C(0)), C(0)), A("sub", C(1.0), V("dx")), V("dx")),
        T(Q("eq", At(V("corner"), C(1)), C(0)), A("sub", C(1.0), V("dy")), V("dy")))
    define("bilinear-taps", ["position"], L([
        ("x0", _integer(A("floor", At(V("position"), C(0))))), ("y0", _integer(A("floor", At(V("position"), C(1))))),
        ("x1", T(Q("eq", V("x0"), C(width - 1)), V("x0"), Z("add", V("x0"), C(1)))),
        ("y1", T(Q("eq", V("y0"), C(height - 1)), V("y0"), Z("add", V("y0"), C(1)))),
        ("dx", A("sub", At(V("position"), C(0)), V("x0"))), ("dy", A("sub", At(V("position"), C(1)), V("y0"))),
    ], Filter(Map(C([[0,0],[1,0],[0,1],[1,1]]), R(point=tap_point,weight=tap_weight), "corner"),
        Q("gt", G(V("item"), "/weight"), C(0.)))))
    tap = V("tap")
    at_tap = lambda channel: call("pixel", G(V("source"), "/pixels"), channel,
        At(G(tap,"/point"),C(0)),At(G(tap,"/point"),C(1)))
    alpha_tap = A("div",A("add",at_tap(C(3)),C(1.)),C(2.)) if channels==4 else C(1.)
    weighted_alpha = A("mul",G(tap,"/weight"), alpha_tap)
    color = _sum(Map(V("taps"), A("mul",weighted_alpha,at_tap(V("channel"))), "tap"))
    if channels==4:
        sampled = L([("alpha",_sum(Map(V("taps"),weighted_alpha,"tap")))],
            Map(Range(C(0),C(channels)), T(Q("eq",V("channel"),C(3)),A("sub",A("mul",C(2.),V("alpha")),C(1.)),
                T(Q("eq",V("alpha"),C(0.)),C(-1.),A("div",color,V("alpha")))), "channel"))
    else:
        sampled = Map(Range(C(0),C(channels)),color,"channel")
    define("bilinear-visible", ["source","taps"], sampled)
    # A flattened pixel underneath a partially transparent front region
    # is not an isolated observation of that region's material.
    define("tap-observed", ["tap","originalCells","region","layer"],
        L([("observed",call("hit",V("originalCells"),G(tap,"/point")))],
            T(Both(Q("eq",G(V("observed"),"/cell/region",C(None)),V("region")),
                Q("eq",G(V("observed"),"/cell/layer",C(None)),V("layer"))),
                Q("ge",G(V("observed"),"/cell/opacity",C(0.0)),C(1.0)),C(False))))
    tap_alpha = call("pixel",G(V("source"),"/pixels"),C(3),At(G(V("tap"),"/point"),C(0)),At(G(V("tap"),"/point"),C(1)))
    define("tap-material-observed",["tap","originalCells","region","layer","source"],
        T(call("tap-observed",V("tap"),V("originalCells"),V("region"),V("layer")),
            Either(Q("ge",tap_alpha,C(1.0)),
                Q("eq",Len(call("visible-hits",V("originalCells"),G(V("tap"),"/point"))),C(1))) if channels==4 else C(True),
            C(False)))
    generated = Map(Range(C(0), C(channels)), At(G(V("completion"), "/values"), Z("add",
        Z("mul", Z("add", Z("mul", V("channel"), At(G(V("completion"), "/shape"), C(2))), V("completionIndex")), C(count)), V("pixel"))), "channel")
    original = Map(Range(C(0), C(channels)), call("pixel", G(V("source"), "/pixels"), V("channel"), At(V("point"), C(0)), At(V("point"), C(1))), "channel")
    source_position = T(Both(Q("eq", G(V("hit"), "/cell/points"), G(V("hit"), "/cell/original")),
        Q("eq", G(V("hit"), "/cell/flow"), C([0.0, 0.0]))), V("point"),
        Call("style.add", Map(C([0, 1]), _sum(Map(C([0, 1, 2]), A("mul", At(G(V("hit"), "/weights"), V("corner")),
        At(At(G(V("hit"), "/cell/original"), V("corner")), V("axis"))), "corner")), "axis"), G(V("hit"), "/cell/flow"))
        )
    define("inverse-position", ["hit", "point"], source_position)
    source_position = call("inverse-position", V("hit"), V("point"))
    # Compare the complete ray, not just its frontmost region. An unchanged
    # flattened observation is already composited, even with partial alpha.
    # Preserve it verbatim instead of compositing it a second time.
    exact_numeric_equal = lambda a,z: Both(Q("ge",a,z),Q("le",a,z))
    same_position = lambda a,z: Both(*(exact_numeric_equal(At(a,C(k)),At(z,C(k))) for k in (0,1)))
    same_ray_layer = L([
        ("currentLayer", At(V("currentRay"), V("item"))),
        ("originalLayer", At(V("originalRay"), V("item"))),
        ("currentPosition", call("inverse-position", V("currentLayer"), V("point"))),
        ("originalPosition", call("inverse-position", V("originalLayer"), V("point")))],
        Both(Q("eq", G(V("currentLayer"), "/cell/region"), G(V("originalLayer"), "/cell/region")),
            Q("eq", G(V("currentLayer"), "/cell/layer"), G(V("originalLayer"), "/cell/layer")),
            exact_numeric_equal(G(V("currentLayer"), "/cell/opacity"), G(V("originalLayer"), "/cell/opacity")),
            Q("eq", Len(G(V("currentLayer"), "/cell/pigment")), C(0)),
            Q("eq", Len(G(V("originalLayer"), "/cell/pigment")), C(0)),
            same_position(V("currentPosition"),V("originalPosition")),
            call("coherent-layer-chart",G(V("originalLayer"),"/cell"),G(V("currentLayer"),"/cell"),V("point"))))
    define("ray-unchanged", ["currentRay", "originalRay", "point"],
        T(Q("eq", Len(V("currentRay")), Len(V("originalRay"))),
            _all(Range(C(0), Len(V("currentRay"))), same_ray_layer), C(False)))
    inside = Both(Q("ge", At(V("position"), C(0)), C(0.0)), Q("le", At(V("position"), C(0)), C(width - 1)),
        Q("ge", At(V("position"), C(1)), C(0.0)), Q("le", At(V("position"), C(1)), C(height - 1)))
    material_policy=plan.get("animation_windows",{}).get("revealedMaterialContinuity")
    from .animation_original_layers import original_plane_terms
    retained_planes=material_policy is not None and original_plane_terms(
        plan.get("observedArtworkLayers",()),define,call)
    all_planes=G(V("source"),"/completeLayerMaterialDomain",C(False)) if retained_planes else C(False)
    all_footprints=G(V("source"),"/completeObservedLayerFootprintDomain",C(False)) if retained_planes else C(False)
    read_plane=call("read-observed-original-plane",V("source"),V("originalCells"),V("region"),V("layer"),V("position")) if retained_planes else C(None)
    enrich_planes=call("admit-original-render-planes",V("source"),V("artwork"),V("originalCells")) if retained_planes else V("source")
    if retained_planes:
        define("partial-inverse-plane",["source","region","layer"],Q("eq",Len(Filter(
            G(V("source"),"/observedOriginalRenderPlanes",C([])),Both(G(V("item"),"/partialMaterial",C(False)),
                Q("eq",G(V("item"),"/region"),V("region")),Q("eq",G(V("item"),"/layer"),V("layer"))))),C(1)))
    def partial_source(hit):
        return call("partial-inverse-plane",V("source"),G(hit,"/cell/region"),G(hit,"/cell/layer")) if retained_planes else C(False)

    # A complete output ray can be reconstructed from separately visible
    # original footprints, even when formerly disjoint regions move into
    # overlap. Do not reuse the flattened composite as each layer's sample.
    # This route establishes only source-observed material; unresolved or
    # originally mixed/hidden samples remain eligible for the existing
    # acquired-backing and learned-completion paths.
    define("isolated-source-tap", ["tap", "originalCells", "region", "layer"],
        L([("ray", call("visible-hits", V("originalCells"), G(V("tap"), "/point")))],
            T(Q("eq", Len(V("ray")), C(1)), L([("only", At(V("ray"), C(0)))],
                Both(Q("eq", G(V("only"), "/cell/region"), V("region")),
                    Q("eq", G(V("only"), "/cell/layer"), V("layer")),
                    Q("ge", G(V("only"), "/cell/opacity"), C(1.0)))), C(False))))
    lattice_sample = Map(Range(C(0), C(channels)),
        call("pixel", G(V("source"), "/pixels"), V("item"),
            At(G(At(V("taps"), C(0)), "/point"), C(0)), At(G(At(V("taps"), C(0)), "/point"), C(1))))
    define("observed-ray-layer", ["hit", "point", "originalCells", "source"],
        L([("position", source_position), ("region", G(V("hit"), "/cell/region")), ("layer", G(V("hit"), "/cell/layer")),
            ("plane",read_plane),("taps", T(Both(Q("eq",V("plane"),C(None)),inside), call("bilinear-taps", V("position")), C([])))],
            T(Either(Q("ne",V("plane"),C(None)),Both(Q("gt", Len(V("taps")), C(0)),
                _all(V("taps"), call("isolated-source-tap", V("item"), V("originalCells"), V("region"), V("layer"))))),
                L([("sample", T(Q("ne",V("plane"),C(None)),G(V("plane"),"/values"),
                    T(Q("eq", Len(V("taps")), C(1)), lattice_sample,call("bilinear-visible", V("source"), V("taps"))))),
                    ("paint", call("pigment", V("sample"), G(V("hit"), "/cell/pigment")))],
                    R(region=V("region"), sourceCoordinate=V("position"), values=V("paint"),
                        **({"originalPlaneSha256":G(V("plane"),"/sourceSha256",C(None)),
                            "calibratedDerivedPlaneSha256":G(V("plane"),"/derivedSha256",C(None)),
                            "definitelyOpaque":Both(G(V("plane"),"/definitelyOpaque",C(False)),
                                Q("ge",G(V("hit"),"/cell/opacity"),C(1.))),
                            "hasInk":Both(G(V("plane"),"/hasInk",C(False)),
                                Q("gt",G(V("hit"),"/cell/opacity"),C(0.)))}
                            if retained_planes else {}),
                        coverage=A("mul", G(V("hit"), "/cell/opacity"),
                            A("div", A("add", At(V("paint"), C(3)), C(1.0)), C(2.0))) if channels==4
                            else G(V("hit"), "/cell/opacity"))), C(None))))
    if retained_planes:
        # Positive contributors are ordered far-to-near. A genuinely
        # opaque measured texel replaces the earlier visible history;
        # exact zero coverage contributes nothing even if a facet moved.
        def visible_signature(ray):
            unknown=R(complete=C(False),visible=C([]))
            fill=R(region=G(V("item"),"/cell/region"),layer=G(V("item"),"/cell/layer"),
                sourceCoordinate=G(V("measured"),"/sourceCoordinate"),
                opacity=G(V("item"),"/cell/opacity"),pigment=G(V("item"),"/cell/pigment"),
                geometry=R(points=G(V("item"),"/cell/points"),original=G(V("item"),"/cell/original"),
                    flow=G(V("item"),"/cell/flow")))
            translucent=R(complete=G(V("acc"),"/complete"),visible=Concat(G(V("acc"),"/visible"),List(V("signature"))))
            opaque=R(complete=C(True),visible=List(V("signature")))
            step=L([("measured",call("observed-ray-layer",V("item"),V("point"),V("originalCells"),V("source")))],
                T(Both(Q("ne",V("measured"),C(None)),Either(
                    Q("ne",G(V("measured"),"/originalPlaneSha256",C(None)),C(None)),
                    Q("ne",G(V("measured"),"/calibratedDerivedPlaneSha256",C(None)),C(None)))),
                    T(G(V("measured"),"/hasInk"),L([("signature",fill)],
                        T(G(V("measured"),"/definitelyOpaque"),opaque,translucent)),V("acc")),unknown))
            return Fold(ray,R(complete=C(True),visible=C([])),step)
        value=lambda side:G(V(side),"/visible")
        lhs=At(value("old"),V("item"));rhs=At(value("now"),V("item"))
        matching=Both(Q("eq",G(lhs,"/region"),G(rhs,"/region")),Q("eq",G(lhs,"/layer"),G(rhs,"/layer")),
            same_position(G(lhs,"/sourceCoordinate"),G(rhs,"/sourceCoordinate")),
            exact_numeric_equal(G(lhs,"/opacity"),G(rhs,"/opacity")),
            Q("eq",G(lhs,"/pigment"),G(rhs,"/pigment")),
            T(Q("eq",G(lhs,"/geometry"),G(rhs,"/geometry")),C(True),
                {"op":"geometry.same-planar-material","first":G(lhs,"/geometry"),"second":G(rhs,"/geometry"),"point":V("point")}))
        define("complete-observed-ray-unchanged",["currentRay","originalRay","originalCells","source","point"],L([
            ("old",visible_signature(V("originalRay"))),("now",visible_signature(V("currentRay")))],
            T(Both(G(V("old"),"/complete"),G(V("now"),"/complete"),Q("eq",Len(value("old")),Len(value("now")))),
                _all(Range(C(0),Len(value("old"))),matching),C(False))))
    # Straight source colors and physical coverage are accumulated bottom to
    # top. A known opaque layer resolves all hidden lower contributions;
    # unknown transmitting material cannot be silently promoted to known.
    unknown_stack=R(known=C(False), coverage=C(0.0), rgb=C([0.0,0.0,0.0]), layers=C([]))
    background_stack=R(known=C(True),
        coverage=A("div",A("add",At(V("background"),C(3)),C(1.0)),C(2.0)) if channels==4 else C(1.0),
        rgb=Map(C([0,1,2]),At(V("background"),V("item"))),layers=C([]))
    layer_rgb=Map(C([0,1,2]),At(G(V("observed"),"/values"),V("item")))
    layer_record=R(region=G(V("observed"),"/region"),sourceCoordinate=G(V("observed"),"/sourceCoordinate"),
        coverage=G(V("observed"),"/coverage"),
        **({"originalPlaneSha256":G(V("observed"),"/originalPlaneSha256",C(None)),
            "calibratedDerivedPlaneSha256":G(V("observed"),"/calibratedDerivedPlaneSha256",C(None))}
            if retained_planes else {}))
    opaque_stack=R(known=C(True),coverage=C(1.0),rgb=layer_rgb,layers=List(layer_record))
    mixed_rgb=Map(C([0,1,2]),A("div",A("add",A("mul",V("alpha"),At(G(V("observed"),"/values"),V("item"))),
        A("mul",V("retained"),At(G(V("acc"),"/rgb"),V("item")))),V("coverage")))
    blended_stack=L([("retained",A("mul",A("sub",C(1.0),V("alpha")),G(V("acc"),"/coverage"))),
        ("coverage",A("add",V("alpha"),V("retained")))],
        R(known=C(True),coverage=V("coverage"),rgb=T(Q("eq",V("retained"),C(0.0)),layer_rgb,mixed_rgb),
            layers=Concat(G(V("acc"),"/layers"),List(layer_record))))
    observed_step=T(Q("le",G(V("item"),"/cell/opacity"),C(0.0)),V("acc"),
        L([("observed",call("observed-ray-layer",V("item"),V("point"),V("originalCells"),V("source")))],
            T(Q("eq",V("observed"),C(None)),unknown_stack,
                L([("alpha",G(V("observed"),"/coverage"))],
                    T(Q("le",V("alpha"),C(0.0)),V("acc"),
                        T(Q("ge",V("alpha"),C(1.0)),opaque_stack,
                            T(G(V("acc"),"/known"),blended_stack,unknown_stack)))))))
    empty_stack=R(known=C(True),coverage=C(0.),rgb=C([-1.,-1.,-1.]),layers=C([]))
    complete_stack=Fold(V("currentRay"),T(all_footprints,empty_stack,
        T(Q("eq",Len(V("originalRay")),C(0)),background_stack,unknown_stack)),observed_step)
    stack_values=Concat(G(V("stack"),"/rgb"),List(A("sub",A("mul",C(2.0),G(V("stack"),"/coverage")),C(1.0)))) if channels==4 else G(V("stack"),"/rgb")
    define("compose-observed-ray", ["currentRay", "originalRay", "originalCells", "source", "point", "background"],
        L([("stack", complete_stack)],
            T(Both(G(V("stack"),"/known"),
                Q("ge",G(V("stack"),"/coverage"),C(1.0)) if channels==3 else C(True)),
                R(values=stack_values, layers=G(V("stack"),"/layers")), C(None))))
    composite_receipts=material_policy is not None and material_policy["schema"].endswith(("/2","/3","/4","/5","/6","/7","/8","/9","/10","/11"))
    isolated_backings=material_policy.get("isolatedBackings") if material_policy is not None else None
    stack_version=material_policy is not None and material_policy["schema"].endswith(("/8","/9","/10","/11"))
    stacked_backings=bool(isolated_backings) and stack_version
    mixed_original=bool(stack_version and material_policy["schema"].endswith("/11"))
    if isolated_backings:
        subpixel_backing=material_policy["schema"].endswith(("/7","/8","/9","/10","/11"))
        registered=material_policy.get("registeredBackingConsensus")
        if registered is not None:
            # Same canonical ID ordering as the independent native reader.
            isolated_backings=sorted(isolated_backings,key=lambda row:row["backingId"])
        # The lower layer is the immediately underlying actual moved region.
        # An independently measured patch is not a new guess from the flattened
        # completion, and its unsupported neighbouring pixels stay unresolved.
        lower=V("lower")
        rect=G(V("item"),"/sourceRect")
        metadata=[{**{k:v for k,v in row.items() if k not in ("samples","independentCalibration")},
            **({"separateMedia":row["independentCalibration"]["mediaSha256"]} if stacked_backings else {})} for row in isolated_backings]
        within=lambda x,y: Both(
            Q("ge",x,At(rect,C(0))),Q("lt",x,Z("add",At(rect,C(0)),At(rect,C(2)))),
            Q("ge",y,At(rect,C(1))),Q("lt",y,Z("add",At(rect,C(1)),At(rect,C(3)))))
        support=_all(V("backingTaps"),within(At(G(V("tap"),"/point"),C(0)),At(G(V("tap"),"/point"),C(1))),"tap") if subpixel_backing else within(V("x"),V("y"))
        matches=Filter(C(metadata),Both(
            Q("eq",G(V("item"),"/frontRegion"),G(V("front"),"/cell/region")),
            Q("eq",G(V("item"),"/region"),G(lower,"/cell/region")),
            Q("eq",G(V("item"),"/originalOccluder"),G(V("cover"),"/cell/region")),
            Q("eq",G(V("item"),"/artworkSha256"),G(V("source"),"/sourceSha256")),
            Q("eq",G(V("item"),"/channels"),C(channels)),support))
        # Select lazily into a signed tile's authored row. The symbolic
        # evaluator copies values, so never materialize every measured tile
        # (or every channel plane) on each output pixel.
        def backing_row(tile,y0,y1):
            x0,start,w,h=tile["sourceRect"]
            if y1-y0==1:
                return C([[tile["samples"][ch*w*h+y0*w+x] for ch in range(tile["channels"])] for x in range(w)])
            pivot=y0+(y1-y0)//2
            return T(Q("lt",V("y"),C(start+pivot)),backing_row(tile,y0,pivot),backing_row(tile,pivot,y1))
        # Branch on the exact matched tile instead of comparing string keys
        # with the native arithmetic ordering operation.
        def exact_backing_tile(tiles):
            if len(tiles)==1:
                return backing_row(tiles[0],0,tiles[0]["sourceRect"][3])
            pivot=len(tiles)//2
            left=[tile["backingId"] for tile in tiles[:pivot]]
            return T(Q("in",G(V("chart"),"/backingId"),C(left)),
                exact_backing_tile(tiles[:pivot]),exact_backing_tile(tiles[pivot:]))
        define("isolated-backing-pixel",["chart","x","y"],
            At(exact_backing_tile(isolated_backings),Z("sub",V("x"),At(G(V("chart"),"/sourceRect"),C(0)))))
        read_pixel=lambda point: call("isolated-backing-pixel",V("chart"),At(point,C(0)),At(point,C(1)))
        if subpixel_backing:
            alpha=lambda values: A("div",A("add",At(values,C(3)),C(1.)),C(2.)) if channels==4 else C(1.)
            premult=L([("values",read_pixel(G(V("tap"),"/point"))),("coverage",alpha(V("values")))],R(
                weight=G(V("tap"),"/weight"),values=Map(Range(C(0),C(channels)),
                    T(Q("eq",V("axis"),C(3)),V("coverage"),A("mul",V("coverage"),At(V("values"),V("axis")))),"axis")))
            lhs=At(G(V("left"),"/values"),V("axis"))
            rhs=At(G(V("right"),"/values"),V("axis"))
            within_contrast=Q("le",A("abs",A("sub",lhs,rhs)),
                G(V("chart"),"/sampling/maximumTapPremultipliedDifference"))
            contrast=_all(V("premultTaps"),
                _all(V("premultTaps"),_all(Range(C(0),C(channels)),within_contrast,"axis"),"right"),"left")
            def sum_channel(axis):
                return _sum(Map(V("premultTaps"),A("mul",G(V("item"),"/weight"),At(G(V("item"),"/values"),axis))))
            clamp=lambda v: A("max",C(-1.),A("min",C(1.),v))
            filtered=L([("premultTaps",Map(V("backingTaps"),premult,"tap")),
                ("coverage",sum_channel(C(3)) if channels==4 else C(1.))],
                T(Both(contrast,Q("gt",V("coverage"),C(0.))),Map(Range(C(0),C(channels)),
                    T(Q("eq",V("axis"),C(3)),clamp(A("sub",A("mul",C(2.),V("coverage")),C(1.))),
                        clamp(A("div",sum_channel(V("axis")),V("coverage")))),"axis"),C(None)))
            observed=T(Q("eq",Len(V("backingTaps")),C(1)),read_pixel(List(V("x"),V("y"))),filtered)
            proof_scope={"sampling":T(Q("eq",Len(V("backingTaps")),C(1)),C("exact-lattice"),C("bounded-premultiplied-bilinear/1"))}
            proof_point=V("position")
        else:
            observed=read_pixel(List(V("x"),V("y")))
            proof_scope={}
            proof_point=List(V("x"),V("y"))
        rgba_observed=Map(Range(C(0),C(channels)),T(Q("eq",V("item"),C(3)),
            A("sub",A("mul",C(2.),A("mul",V("lowerOpacity"),A("div",A("add",At(V("observed"),C(3)),C(1.)),C(2.)))),C(1.)),
            At(V("observed"),V("item")))) if channels==4 else V("observed")
        adequate=Q("eq",Len(V("charts")),C(1))
        if registered is not None:
            # Each original view must support every positive filter tap; no
            # assembling unverified parts from different captures. Compare
            # actual separate view taps before choosing one original raster.
            adequate=Both(Q("ge",Len(V("charts")),C(registered["minimumViews"])),
                Q("le",Len(V("charts")),C(registered["maximumViews"])))
            samples=L([("chart",V("view"))],
                R(filtered=observed,taps=Map(V("backingTaps"),G(premult,"/values"),"tap")))
            difference=A("sub",At(V("a"),V("channel")),At(V("z"),V("channel")))
            comparison=L([("a",At(G(V("leftView"),"/taps"),V("tapIndex"))),
                ("z",At(G(V("rightView"),"/taps"),V("tapIndex")))],
                _all(Range(C(0),C(channels)),Q("le",A("abs",difference),
                    C(registered["maximumPremultipliedDisagreement"])),"channel"))
            all_agree=_all(V("sampledViews"),_all(V("sampledViews"),
                _all(Range(C(0),Len(V("backingTaps"))),comparison,"tapIndex"),"rightView"),"leftView")
            view_color=G(V("item"),"/filtered")
            positive_coverage=T(Q("ne",view_color,C(None)),
                Q("gt",At(view_color,C(3)),C(-1.)) if channels==4 else C(True),C(False))
            observed=L([("sampledViews",Map(V("charts"),samples,"view"))],
                T(Both(_all(V("sampledViews"),positive_coverage),all_agree),
                    G(At(V("sampledViews"),C(0)),"/filtered"),C(None)))
            proof_scope["registeredBackingViews"]=Map(V("charts"),G(V("item"),"/backingId"))
        read_backing=L([("charts",matches)],T(adequate,L([
            ("chart",At(V("charts"),C(0))),("observed",observed)],
            T(Q("ne",V("observed"),C(None)),L([("effective",rgba_observed)],
                T(Q("gt",At(V("effective"),C(3)),C(-1.)) if channels==4 else C(True),
                    R(values=V("effective"),separateMedia=G(V("chart"),"/separateMedia",C(None)),
                        proof=R(backingId=G(V("chart"),"/backingId"),region=G(lower,"/cell/region"),
                        originalOccluder=G(V("cover"),"/cell/region"),sourceCoordinate=proof_point,
                        currentLayer=G(lower,"/cell/layer"),originalCoverLayer=G(V("cover"),"/cell/layer"),
                        surfaceOpacity=V("lowerOpacity"),noInterveningLayers=C(not stacked_backings),**proof_scope)),
                    C(None))),C(None))),C(None)))
        original_lower=Filter(V("originalCells"),Q("eq",G(V("item"),"/region"),G(lower,"/cell/region")))
        observed_tap_cover=L([("tapCover",call("hit",V("originalCells"),G(V("tap"),"/point")))],Both(
            Q("eq",G(V("tapCover"),"/cell/region",C(None)),G(V("cover"),"/cell/region")),
            Q("eq",G(V("tapCover"),"/cell/layer",C(None)),G(V("cover"),"/cell/layer")),
            Q("ge",G(V("tapCover"),"/cell/opacity",C(0.)),C(1.)))) if mixed_original else C(True)
        complete_footprint=_all(V("backingTaps"),
            Both(Q("ne",call("hit",original_lower,G(V("tap"),"/point")),C(None)),observed_tap_cover),"tap")
        eligible=L([("position",L([("hit",lower)],source_position)),
            ("cover",T(inside,call("hit",V("originalCells"),V("position")),C(None))),
            ("lowerOpacity",G(lower,"/cell/opacity")),
            ("xFloor",A("floor",At(V("position"),C(0)))),("yFloor",A("floor",At(V("position"),C(1)))),
            ("x",_integer(V("xFloor"))),("y",_integer(V("yFloor"))),
            ("backingTaps",T(inside,call("bilinear-taps",V("position")),C([])) if subpixel_backing else C([]))],
            T(Both(Q("ne",V("cover"),C(None)),Q("ne",G(V("cover"),"/cell/region",C(None)),G(lower,"/cell/region")),
                Q("ge",G(V("cover"),"/cell/opacity",C(None)),C(1.)),
                Q("gt",G(V("cover"),"/cell/layer",C(-1)),G(lower,"/cell/layer")),
                Both(Q("gt",Len(V("backingTaps")),C(0)),complete_footprint) if subpixel_backing else Both(
                    Q("le",At(V("position"),C(0)),V("xFloor")),Q("ge",At(V("position"),C(0)),V("xFloor")),
                    Q("le",At(V("position"),C(1)),V("yFloor")),Q("ge",At(V("position"),C(1)),V("yFloor"))),
                Q("eq",Len(G(lower,"/cell/pigment")),C(0)),
                Q("ge",V("lowerOpacity"),C(1.)) if channels==3 and not stacked_backings else Q("gt",V("lowerOpacity"),C(0.)),
                # No unobserved, distinct lower layer beneath the isolated backing.
                C(True) if stacked_backings else
                Q("eq",call("hit",Filter(V("cells"),Q("lt",G(V("item"),"/layer"),G(lower,"/cell/layer"))),V("point")),C(None))),
                read_backing,C(None)))
        if stacked_backings:
            if mixed_original:
                # A moved chart which was already directly visible is not
                # required to fabricate a different original backing tile.
                straight=G(V("measured"),"/values")
                effective=Concat(Map(C([0,1,2]),At(straight,V("ch")),"ch"),
                    List(A("sub",A("mul",C(2.),G(V("measured"),"/coverage")),C(1.)))) if channels==4 else straight
                directly_observed=T(Q("eq",Len(G(lower,"/cell/pigment")),C(0)),
                    call("observed-ray-layer",lower,V("point"),V("originalCells"),V("source")),C(None))
                eligible=L([("measured",directly_observed)],T(Both(Q("ne",V("measured"),C(None)),
                    Q("eq",G(V("measured"),"/originalPlaneSha256",C(None)),C(None)),
                    Q("eq",G(V("measured"),"/calibratedDerivedPlaneSha256",C(None)),C(None)),
                    Q("gt",G(V("measured"),"/coverage",C(0.)),C(0.))),
                    R(values=effective,separateMedia=C(None),proof=R(sourceKind=C("visible-original-footprint"),
                        region=G(lower,"/cell/region"),currentLayer=G(lower,"/cell/layer"),
                        sourceCoordinate=G(V("measured"),"/sourceCoordinate"),surfaceOpacity=G(lower,"/cell/opacity"))),eligible))
            define("isolated-backed-layer",["front","lower","cells","originalCells","source","point"],eligible)
            candidates=Filter(call("visible-hits",V("cells"),V("point")),
                Q("lt",G(V("item"),"/cell/layer"),G(V("front"),"/cell/layer")))
            layer_indices={"op":"unique","order":"numeric","value":Map(V("candidateHits"),G(V("item"),"/cell/layer"))}
            at_layer=L([("hitsAtLayer",Filter(V("candidateHits"),Q("eq",G(V("item"),"/cell/layer"),V("depth")))),
                ("firstAtLayer",At(V("hitsAtLayer"),C(0)))],
                T(_all(V("hitsAtLayer"),call("coherent-layer-chart",G(V("firstAtLayer"),"/cell"),G(V("item"),"/cell"),V("point"))),
                    call("isolated-backed-layer",V("front"),V("firstAtLayer"),V("cells"),V("originalCells"),V("source"),V("point")),C(None)))
            lower_layers=Map(V("depths"),at_layer,"depth")
            coverage=lambda rgba: A("div",A("add",At(rgba,C(3)),C(1.)),C(2.)) if channels==4 else G(V("item"),"/proof/surfaceOpacity")
            apply=L([("rgba",G(V("item"),"/values")),("a",coverage(V("rgba"))),("remain",A("sub",C(1.),V("a")))],R(
                coverage=A("add",V("a"),A("mul",V("remain"),G(V("acc"),"/coverage"))),
                premult=Map(C([0,1,2]),A("add",A("mul",V("a"),At(V("rgba"),V("axis"))),
                    A("mul",V("remain"),At(G(V("acc"),"/premult"),V("axis")))),"axis")))
            if mixed_original:
                reversals=Map(Range(C(0),Len(V("depths"))),
                    At(V("depths"),Z("sub",Z("sub",Len(V("depths")),C(1)),V("index"))),"index")
                scan=T(Both(Q("eq",G(V("acc"),"/closed"),C(False)),Q("eq",G(V("acc"),"/invalid"),C(False))),
                    T(Q("lt",Len(G(V("acc"),"/rows")),C(material_policy["maximumBackedLayersPerRay"])),
                        L([("rayLayer",at_layer)],T(Q("ne",V("rayLayer"),C(None)),L([("item",V("rayLayer"))],
                            R(rows=Concat(List(V("item")),G(V("acc"),"/rows")),
                                closed=Q("ge",coverage(G(V("item"),"/values")),C(1.)),invalid=C(False))),
                            R(rows=C([]),closed=C(False),invalid=C(True)))),
                        R(rows=C([]),closed=C(False),invalid=C(True))),V("acc"))
                lower_layers=L([("knownSuffix",Fold(reversals,R(rows=C([]),closed=C(False),invalid=C(False)),scan,"depth"))],
                    T(G(V("knownSuffix"),"/invalid"),List(C(None)),G(V("knownSuffix"),"/rows")))
            # This stack is ordered from farthest to nearest; each newly
            # composited layer is an independently sampled actual foreground.
            fold=Fold(V("observedLayers"),R(coverage=C(0.),premult=C([0.,0.,0.])),apply)
            rgb=Map(C([0,1,2]),A("max",C(-1.),A("min",C(1.),
                A("div",At(G(V("mixture"),"/premult"),V("item")),G(V("mixture"),"/coverage")))))
            rgba=Concat(rgb,List(A("sub",A("mul",C(2.),G(V("mixture"),"/coverage")),C(1.)))) if channels==4 else rgb
            separately_acquired=Filter(V("observedLayers"),Q("ne",G(V("item"),"/separateMedia",C(None)),C(None))) if mixed_original else V("observedLayers")
            distinct_media={"op":"unique","value":Map(separately_acquired,G(V("item"),"/separateMedia"))}
            # Without an encoded alpha channel RGB cannot represent a
            # stack still transmitting beyond its measured support. A
            # separately observed opaque member closes that support;
            # other measured RGB members may still carry dynamic opacity.
            rgb_closed=Q("gt",Len(Filter(V("observedLayers"),Q("ge",G(V("item"),"/proof/surfaceOpacity"),C(1.)))),C(0)) if channels==3 else C(True)
            complete=L([("observedLayers",lower_layers)],T(Both(_all(V("observedLayers"),Q("ne",V("item"),C(None))),
                Q("eq",Len(distinct_media),Len(separately_acquired)),rgb_closed),L([("mixture",fold)],T(Q("gt",G(V("mixture"),"/coverage"),C(0.)),
                    R(values=rgba,proof=Map(V("observedLayers"),G(V("item"),"/proof"))),C(None))),C(None)))
            define("isolated-backing",["front","cells","originalCells","source","point"],
                L([("candidateHits",candidates),("depths",layer_indices)],
                    T(Both(Q("gt",Len(V("depths")),C(0)),C(True) if mixed_original else
                        Q("le",Len(V("depths")),C(material_policy["maximumBackedLayersPerRay"]))),
                        complete,C(None))))
        else:
            define("isolated-backing",["front","cells","originalCells","source","point"],L([
                ("lower",call("hit",Filter(V("cells"),Q("lt",G(V("item"),"/layer"),G(V("front"),"/cell/layer"))),V("point")))],
                T(Q("ne",lower,C(None)),eligible,C(None))))
    inference_policy=plan.get("animation_windows",{}).get("registeredInferredPaint",{})
    inference_tiles=inference_policy.get("tiles",())
    if inference_tiles:
        metadata=[{**{k:v for k,v in row.items() if k not in ("values","support","membership","sourceTransform","pins")},
            "sourceViewIds":row.get("sourceViewIds",[row["chartId"]])} for row in inference_tiles]
        def tile_row(tile,y0,y1):
            x0,start,w,h=tile["sourceRect"]
            if y1-y0==1:
                members=tile.get("membership")
                ids=tile.get("sourceViewIds",[tile["chartId"]])
                def enrolled(x):
                    at=y0*w+x
                    if not tile["support"][at]:
                        return None
                    mask=members[at] if members is not None else 1
                    return [[tile["values"][ch*w*h+at] for ch in range(channels)],
                        [i for i in range(len(ids)) if mask&(1<<i)]]
                return C([enrolled(x) for x in range(w)])
            pivot=y0+(y1-y0)//2
            return T(Q("lt",V("y"),C(start+pivot)),tile_row(tile,y0,pivot),tile_row(tile,pivot,y1))
        def tile_switch(tiles):
            if len(tiles)==1:
                return tile_row(tiles[0],0,tiles[0]["sourceRect"][3])
            pivot=len(tiles)//2
            return T(Q("in",G(V("chart"),"/chartId"),C([r["chartId"] for r in tiles[:pivot]])),
                tile_switch(tiles[:pivot]),tile_switch(tiles[pivot:]))
        active=[tile for tile in inference_tiles if tile["channels"]==channels]
        if active:
            define("inferred-chart-texel",["chart","x","y"],
                At(tile_switch(active),Z("sub",V("x"),At(G(V("chart"),"/sourceRect"),C(0)))))
            rect=G(V("item"),"/sourceRect")
            xy_tap=G(V("tap"),"/point")
            tx,ty=At(xy_tap,C(0)),At(xy_tap,C(1))
            same_cell=lambda witness,cell:Both(Q("eq",G(witness,"/cell/region",C(None)),G(cell,"/cell/region")),
                Q("eq",G(witness,"/cell/layer",C(None)),G(cell,"/cell/layer")))
            physics=L([("occlusion",call("hit",V("originalCells"),xy_tap)),
                ("layerHit",call("hit",V("originalLayer"),xy_tap))],
                Both(same_cell(V("occlusion"),V("cover")),same_cell(V("layerHit"),V("hit")),
                    Q("ge",G(V("occlusion"),"/cell/opacity",C(0.)),C(1.))))
            in_rect=Both(Q("ge",tx,At(rect,C(0))),Q("lt",tx,Z("add",At(rect,C(0)),At(rect,C(2)))),
                Q("ge",ty,At(rect,C(1))),Q("lt",ty,Z("add",At(rect,C(1)),At(rect,C(3)))))
            possible=Filter(C(metadata),Both(Q("eq",G(V("item"),"/artworkSha256"),G(V("source"),"/sourceSha256")),
                Q("eq",G(V("item"),"/channels"),C(channels)),
                Q("eq",G(V("item"),"/region"),G(V("hit"),"/cell/region")),
                Q("eq",G(V("item"),"/originalOccluder"),G(V("cover"),"/cell/region")),
                _all(V("taps"),in_rect,"tap")))
            row=R(weight=G(V("tap"),"/weight"),point=xy_tap,texel=call("inferred-chart-texel",V("chart"),tx,ty))
            adjacent_distance=A("add",*(A("abs",A("sub",At(G(V("side"),"/point"),C(i)),
                At(G(V("neighbour"),"/point"),C(i)))) for i in range(2)))
            jointly_observed=Q("gt",Len(Filter(G(V("side"),"/texel/1",C([])),
                Q("in",V("item"),G(V("neighbour"),"/texel/1",C([]))))),C(0))
            # The material atlas may use different views on opposite sides
            # of its verified overlap, but every positive adjacent filter
            # connection still has an actual shared registered source.
            safe_footprint=_all(V("rows"),_all(V("rows"),Either(Q("lt",adjacent_distance,C(1)),Q("gt",adjacent_distance,C(1)),
                jointly_observed),"neighbour"),"side")
            samples=L([("rows",Map(V("taps"),row,"tap"))],
                T(Both(_all(V("rows"),Q("ne",G(V("item"),"/texel",C(None)),C(None))),safe_footprint),V("rows"),C(None)))
            candidate=L([("rows",samples)],T(Q("ne",V("rows"),C(None)),R(chart=V("chart"),rows=V("rows")),C(None)))
            row_alpha=lambda node:A("div",A("add",At(G(node,"/texel/0"),C(3)),C(1.)),C(2.)) if channels==4 else C(1.)
            w=A("mul",G(V("item"),"/weight"),row_alpha(V("item")))
            coverage=_sum(Map(V("rows"),w))
            weighted=_sum(Map(V("rows"),A("mul",w,At(G(V("item"),"/texel/0"),V("channel")))))
            contributors=Map({"op":"unique","value":_flat(Map(V("rows"),G(V("item"),"/texel/1")))},
                At(G(V("chart"),"/sourceViewIds"),V("item")))
            pixels=Map(Range(C(0),C(channels)),T(Q("eq",V("channel"),C(3)),
                A("sub",A("mul",C(2.),V("coverage")),C(1.)),A("div",weighted,V("coverage"))),"channel")
            selected=L([("candidate",At(V("candidates"),C(0))),("chart",G(V("candidate"),"/chart")),
                ("rows",G(V("candidate"),"/rows")),("coverage",coverage)],
                T(Q("gt",V("coverage"),C(0.)),R(values=pixels,provenance=R(chartId=G(V("chart"),"/chartId"),
                    sourceCoordinate=V("position"),heldOutCoverage=G(V("chart"),"/observedCoverage"),
                    maximumHeldOutDifference=G(V("chart"),"/maximumHeldOutDifference"),contributingViews=contributors,
                    maximumViewDisagreement=G(V("chart"),"/maximumViewDisagreement",C(0.)),
                    isOriginalObservation=C(False))),C(None)))
            define("registered-inferred-material",["hit","originalCells","source","point"],L([
                ("position",source_position),
                ("cover",T(inside,call("hit",V("originalCells"),V("position")),C(None))),
                ("originalLayer",Filter(V("originalCells"),Q("eq",G(V("item"),"/region"),G(V("hit"),"/cell/region")))),
                ("taps",T(inside,call("bilinear-taps",V("position")),C([]))),
            ],T(Both(Q("ne",V("cover"),C(None)),Q("ge",G(V("cover"),"/cell/opacity",C(0.)),C(1.)),
                Q("gt",G(V("cover"),"/cell/layer",C(-1)),G(V("hit"),"/cell/layer")),
                Q("gt",Len(V("taps")),C(0)),_all(V("taps"),physics,"tap")),L([
                    ("candidates",Filter(Map(possible,candidate,"chart"),Q("ne",V("item"),C(None))))],
                    T(Q("eq",Len(V("candidates")),C(1)),selected,C(None))),C(None))))
        else:
            inference_tiles=()

    if local_native is not None:
        conditioned=Filter(G(V("source"),"/nativeChartCandidates/rows",C([])),Both(
            Q("eq",G(V("item"),"/pixelIndex"),V("pixel")),
            Q("eq",G(V("item"),"/region"),G(V("hit"),"/cell/region")),
            Q("eq",G(V("item"),"/layer"),G(V("hit"),"/cell/layer")),
            same_position(G(V("item"),"/sourceCoordinate"),V("position")),
            Q("in",G(V("item"),"/method"),C(["noncollinear-source-chart","opposing-source-chart-chords","repeated-observed-source-pattern"])),
            Q("eq",G(V("item"),"/isOriginalObservation"),C(False))))
        define("native-source-chart-material",["hit","source","point","pixel"],L([
            ("position",source_position),("matching",conditioned)],
            T(Both(Q("eq",Len(V("matching")),C(1)),Q("eq",partial_source(V("hit")),C(False))),At(V("matching"),C(0)),C(None))))

    # Sample each actual original material layer independently. Direct
    # original paint wins over every hypothesis; separately validated
    # alternate paint wins over the bounded source-chart and learned fills.
    layer_policy=plan.get("animation_windows",{}).get("learnedLayerCompletion")
    material_anchor=layer_policy is not None and layer_policy["schema"].endswith("/2")
    if layer_policy is not None:
        row=V("entry")
        screen=Map(Range(C(0),C(channels)),At(G(V("tensor"),"/values"),Z("add",Z("mul",
            Z("add",Z("mul",V("channel"),At(G(V("tensor"),"/shape"),C(2))),V("completionIndex")),C(count)),V("pixel"))),"channel")
        # A compatible original triangle must cover both ends of a positive
        # filter tap; no unrelated foreground or disconnected rest chart
        # can supply pigment merely by being close in raster coordinates.
        facet=V("facet")
        t=V("tap")
        covers=lambda at:Q("ne",{"op":"geometry.planar-ray-weights","points":G(facet,"/points"),"point":at},C(None))
        original_support=Q("gt",Len(Filter(V("ownerFacets"),Both(covers(V("restPoint")),covers(G(t,"/point"))),"facet")),C(0))
        normalized=Map(V("retainedTaps"),R(point=G(V("item"),"/point"),
            weight=A("div",G(V("item"),"/weight"),V("mass"))))
        retained_color=call("bilinear-visible",R(pixels=V("tensor")),normalized)
        anchored=L([
            ("restPoint",source_position),
            ("inside",Require(Both(Q("ge",At(V("restPoint"),C(0)),C(0.)),Q("le",At(V("restPoint"),C(0)),C(width-1)),
                Q("ge",At(V("restPoint"),C(1)),C(0.)),Q("le",At(V("restPoint"),C(1)),C(height-1)),
                Q("eq",G(V("completion"),"/layerBank/schema"),C("asterion.native-planar-learned-layer-bank/2")),
                Q("eq",G(V("completion"),"/layerBank/anchorFrame"),C(0)),
                Q("eq",G(V("tensor"),"/shape"),C([1,channels,1,height,width]))),C(True),
                "signed-first-phase-learned-material-must-lie-in-its-actual-original-chart")),
            ("ownerFacets",Filter(V("originalCells"),Both(
                Q("eq",G(V("item"),"/region"),G(V("hit"),"/cell/region")),Q("eq",G(V("item"),"/layer"),G(V("hit"),"/cell/layer")),
                Q("gt",G(V("item"),"/opacity"),C(0.))))),
            ("retainedTaps",Filter(call("bilinear-taps",V("restPoint")),original_support,"tap")),
            ("mass",_sum(Map(V("retainedTaps"),G(V("item"),"/weight")))),
        ],Require(Q("gt",V("mass"),C(0.)),retained_color,
            "reference-conditioned-learned-anchor-needs-a-connected-original-pixel-footprint"))
        define("learned-material-pixel",["hit","completion","completionIndex","pixel","originalCells","point"],L([
            ("matches",Filter(G(V("completion"),"/layerBank/regions"),Both(
                Q("eq",G(row,"/region"),G(V("hit"),"/cell/region")),
                Q("eq",G(row,"/layer"),G(V("hit"),"/cell/layer"))),"entry")),
            ("tensor",G(At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),
                "exact-separately-conditioned-learned-material-for-unresolved-layer"),C(0)),"/media"))],
            anchored if material_anchor else screen))
    if layer_policy is not None or inference_tiles or local_native is not None:
        candidate=L([
            ("inferred",call("registered-inferred-material",V("item"),V("originalCells"),V("source"),V("point")) if inference_tiles else C(None)),
            ("local",T(Q("eq",V("inferred"),C(None)),call("native-source-chart-material",V("item"),V("source"),V("point"),V("pixel")),
                C(None)) if local_native is not None else C(None)),
            ("raw",T(Q("ne",V("inferred"),C(None)),G(V("inferred"),"/values"),
                T(Q("ne",V("local"),C(None)),G(V("local"),"/values"),
                    call("learned-material-pixel",V("item"),V("completion"),V("completionIndex"),V("pixel"),V("originalCells"),V("point"))
                        if layer_policy is not None else C(None))))],
            T(Q("ne",V("raw"),C(None)),L([
                ("paint",call("pigment",V("raw"),G(V("item"),"/cell/pigment"))),
                ("alpha",A("mul",G(V("item"),"/cell/opacity"),
                    A("div",A("add",At(V("paint"),C(3)),C(1.)),C(2.))) if channels==4 else G(V("item"),"/cell/opacity"))],
                R(values=V("paint"),coverage=V("alpha"),registeredPaint=G(V("inferred"),"/provenance",C(None)),
                    nativeChartMethod=G(V("local"),"/method",C(None)))),C(None)))
        initial=Merge(background_stack,R(known=C(True),registeredPaint=C([]),nativeChartMethods=C([])))
        unknown=R(coverage=C(0.),rgb=C([-1.,-1.,-1.]),known=C(False),registeredPaint=C([]),nativeChartMethods=C([]))
        def compound(use_lower):
            return L([("under",A("mul",G(V("acc"),"/coverage"),A("sub",C(1.),V("alpha"))) if use_lower else C(0.)),
                ("coverage",A("add",V("alpha"),V("under"))),
                ("provenance",G(V("selected"),"/registeredPaint",C(None))),
                ("localMethod",G(V("selected"),"/nativeChartMethod",C(None)))],
                R(coverage=V("coverage"),known=C(True),registeredPaint=Concat(
                    G(V("acc"),"/registeredPaint") if use_lower else C([]),
                    T(Q("ne",V("provenance"),C(None)),List(V("provenance")),C([]))),
                    nativeChartMethods=Concat(G(V("acc"),"/nativeChartMethods") if use_lower else C([]),
                        T(Q("ne",V("localMethod"),C(None)),List(V("localMethod")),C([]))),
                    rgb=Map(C([0,1,2]),A("div",A("add",
                        A("mul",V("alpha"),At(G(V("selected"),"/values"),V("ch"))),
                        A("mul",V("under"),At(G(V("acc"),"/rgb"),V("ch")))),V("coverage")),"ch")))
        backing_color=L([
            ("observed",call("observed-ray-layer",V("item"),V("point"),V("originalCells"),V("source"))),
            ("selected",T(Q("ne",V("observed"),C(None)),V("observed"),candidate)),
            ("alpha",G(V("selected"),"/coverage",C(0.))),
        ],T(Q("eq",V("selected"),C(None)),unknown,
            T(Q("le",V("alpha"),C(0.)),V("acc"),
                T(Q("ge",V("alpha"),C(1.)),compound(False),
                    T(G(V("acc"),"/known"),compound(True),unknown)))))
        backdrop=Fold(V("lowerRay"),initial,backing_color)
        define("learned-composite-backing",["lowerRay","originalCells","source","point","background","completion","completionIndex","pixel"],
            L([("stack",backdrop)],T(G(V("stack"),"/known"),
                R(values=stack_values,registeredPaint=G(V("stack"),"/registeredPaint"),
                    nativeChartMethods=G(V("stack"),"/nativeChartMethods")),C(None))))

    material_payload=R(region=V("region"),originalOccluder=G(V("visible"),"/cell/region"),
        sourceCoordinate=V("position"),currentLayer=G(V("hit"),"/cell/layer"),sourceCoverLayer=G(V("visible"),"/cell/layer"),
        completionWasGenerated=C(True),completionSample=V("layerGenerated"),surfaceOpacity=G(V("hit"),"/cell/opacity"),
        pigmentOperationCount=Len(G(V("hit"),"/cell/pigment")),
        usesGeneratedBackground=Both(Q("eq",V("isolatedBacking"),C(None)),Q("ne",V("originalHit"),C(None))))
    if local_native is not None:
        material_payload=Merge(material_payload,R(sourceChartMaterialHypothesis=Q("ne",V("nativeChartPaint"),C(None)),
            sourceChartMaterialMethod=G(V("nativeChartPaint"),"/method",C(None))))
    if layer_policy is not None or inference_tiles or local_native is not None:
        material_payload=Merge(material_payload,R(unobservedLayeredBackground=Both(
            Q("eq",V("isolatedBacking"),C(None)),
            Either(Q("ne",V("learnedBacking"),C(None)),Q("ne",V("originalHit"),C(None))))))
    if composite_receipts:
        material_payload=Merge(material_payload,R(pigmentLaws=Map(G(V("hit"),"/cell/pigment"),R(value=G(V("item"),"/value"),units=G(V("item"),"/units"),
                operator=G(V("item"),"/operator"),boundary=G(V("item"),"/boundary"),composition=G(V("item"),"/composition")))))
    if isolated_backings:
        key="isolatedBackingStack" if stacked_backings else "isolatedBacking"
        material_payload=Merge(material_payload,R(**{key:G(V("isolatedBacking"),"/proof",C(None))}))
    actual_tap_observation=T(partial_source(V("hit")),
        call("isolated-source-tap",V("item"),V("originalCells"),V("region"),V("layer")),
        call("tap-material-observed",V("item"),V("originalCells"),V("region"),V("layer"),V("source")))
    warped = L([("position", source_position), ("visible", T(inside, call("hit", V("originalCells"), V("position")), C(None))),
        ("region", G(V("hit"), "/cell/region")), ("layer", G(V("hit"), "/cell/layer")),
        ("visibleCentre", Both(Q("ne", V("visible"), C(None)),
            Q("eq", G(V("visible"), "/cell/region", C(None)), V("region")),
            Q("eq", G(V("visible"), "/cell/layer", C(None)), V("layer")))),
        ("stationary", Both(V("visibleCentre"),same_position(V("position"),V("point")))),
        ("taps", T(V("visibleCentre"),call("bilinear-taps",V("position")),C([]))),
        ("known", Both(V("visibleCentre"),Q("gt",Len(V("taps")),C(0)),_all(V("taps"),actual_tap_observation))),
        ("unchanged", Both(V("stationary"), V("known"), Q("ge", G(V("hit"), "/cell/opacity"), C(1.0)),
            Q("eq", Len(G(V("hit"), "/cell/pigment")), C(0)),
            Q("eq", At(V("original"), C(3)), C(1.0)) if channels==4 else C(True))),
        ("revealedMaterial",Both(Q("eq",V("known"),C(False)),Q("ne",V("visible"),C(None)),
            Q("ne",G(V("visible"),"/cell/region",C(None)),V("region")),
            Q("ge",G(V("visible"),"/cell/opacity",C(None)),C(1.0)),
            Q("gt",G(V("visible"),"/cell/layer",C(-1)),G(V("hit"),"/cell/layer")))),
        ("inferredReason", T(V("known"), C(None),T(V("revealedMaterial"),C("newly-revealed-originally-occluded-material"),
            T(V("visibleCentre"),
                T(Q("lt",G(V("visible"),"/cell/opacity",C(None)),C(1.0)),C("original-source-layer-mixture-not-isolated"),
                    C("occlusion-crosses-source-filter-footprint")),
                C("no-observed-source-at-inverse-coordinate"))))),
        ("registeredPaint",T(V("revealedMaterial"),call("registered-inferred-material",V("hit"),V("originalCells"),
            V("source"),V("point")),C(None)) if inference_tiles else C(None)),
        ("nativeChartPaint",T(Both(Q("eq",V("known"),C(False)),Q("eq",V("registeredPaint"),C(None))),
            call("native-source-chart-material",V("hit"),V("source"),V("point"),V("pixel")),C(None))
            if local_native is not None else C(None)),
        ("layerGenerated",T(Q("ne",V("registeredPaint"),C(None)),G(V("registeredPaint"),"/values"),
            T(Q("ne",V("nativeChartPaint"),C(None)),G(V("nativeChartPaint"),"/values"),
                T(V("known"),V("generated"),call("learned-material-pixel",V("hit"),V("completion"),V("completionIndex"),V("pixel"),V("originalCells"),V("point")))
                    if layer_policy is not None else V("generated")))),
        ("sample", T(V("known"),T(V("stationary"),V("original"),call("bilinear-visible",V("source"),V("taps"))), V("layerGenerated"))),
        ("sample", call("pigment", V("sample"), G(V("hit"), "/cell/pigment"))),
        ("alpha", A("mul", G(V("hit"), "/cell/opacity"), A("div", A("add", At(V("sample"), C(3)), C(1.0)), C(2.0))) if channels == 4 else G(V("hit"), "/cell/opacity")),
        ("isolatedBacking",T(Both(V("revealedMaterial"),Q("lt",V("alpha"),C(1.0))),
            call("isolated-backing",V("hit"),V("cells"),V("originalCells"),V("source"),V("point")),C(None))
            if isolated_backings else C(None)),
        ("learnedBacking",T(Both(Q("lt",V("alpha"),C(1.)),Q("eq",V("isolatedBacking"),C(None)),
            Q("gt",Len(V("currentRay")),C(1))),
            call("learned-composite-backing",Filter(V("currentRay"),Q("lt",G(V("item"),"/cell/layer"),V("layer"))),
                V("originalCells"),V("source"),V("point"),
                T(Q("eq",V("originalHit"),C(None)),V("original"),V("generated")),
                V("completion"),V("completionIndex"),V("pixel")),C(None))
            if layer_policy is not None or inference_tiles or local_native is not None else C(None)),
        ("background", T(Q("ne",V("isolatedBacking"),C(None)),G(V("isolatedBacking"),"/values"),
            T(Q("ne",V("learnedBacking"),C(None)),G(V("learnedBacking"),"/values"),
                T(Q("eq", V("originalHit"), C(None)), V("original"), V("generated"))))),
        ("backgroundAlpha", A("div", A("add", At(V("background"), C(3)), C(1.0)), C(2.0)) if channels == 4 else C(1.0)),
        ("outputAlpha", A("add", V("alpha"), A("mul", A("sub", C(1.0), V("alpha")), V("backgroundAlpha"))))],
        R(values=T(V("unchanged"), V("original"), Map(Range(C(0), C(channels)), T(Q("eq", V("channel"), C(3)), A("sub", A("mul", C(2.0), V("outputAlpha")), C(1.0)),
            T(Q("eq", V("outputAlpha"), C(0.0)), C(-1.0), A("div", A("add", A("mul", V("alpha"), At(V("sample"), V("channel"))),
                A("mul", A("sub", C(1.0), V("alpha")), V("backgroundAlpha"), At(V("background"), V("channel")))), V("outputAlpha")))), "channel")),
            inferred=Both({"op": "not", "value": V("unchanged")}, Either({"op": "not", "value": V("known")},
                Both(Q("lt", V("alpha"), C(1.0)), Either(Q("ne", V("originalHit"), C(None)),
                    Q("ne", V("learnedBacking"), C(None)))))),
            inferredReason=T(V("unchanged"),C(None),T(Q("ne",V("registeredPaint"),C(None)),C("calibrated-view-fractional-material-inference"),
                T(Q("ne",V("nativeChartPaint"),C(None)),C("source-chart-material-hypothesis"),
                    T(Q("ne",V("inferredReason"),C(None)),V("inferredReason"),
                        T(Both(Q("lt",V("alpha"),C(1.)),Either(Q("ne",V("originalHit"),C(None)),
                                Q("ne",V("learnedBacking"),C(None)))),C("underlying-layer-not-observed"),C(None)))))),
            **({"nativeChartMethods":T(V("unchanged"),C([]),Concat(
                T(Both(Q("gt",V("alpha"),C(0.)),Q("ne",V("nativeChartPaint"),C(None))),
                    List(G(V("nativeChartPaint"),"/method")),C([])),
                G(V("learnedBacking"),"/nativeChartMethods",C([]))))} if local_native is not None else {}),
            **({"registeredPaintProvenance":T(V("unchanged"),C([]),Concat(
                T(Both(Q("gt",V("alpha"),C(0.)),Q("ne",V("registeredPaint"),C(None))),
                    List(G(V("registeredPaint"),"/provenance")),C([])),
                G(V("learnedBacking"),"/registeredPaint",C([]))))} if inference_tiles else {}),
            revealedMaterial=T(V("revealedMaterial"),material_payload,C(None)),
            sourceCoordinate=V("position"), region=V("region")))
    define("sample-pixel", ["cells", "originalCells", "source", "completion", "completionIndex", "pixel"], L([
        ("point", xy),
        ("currentRay", call("visible-hits", V("cells"), V("point"))),
        ("originalRay", call("visible-hits", V("originalCells"), V("point"))),
        ("hit", nearest(V("currentRay"))), ("originalHit", nearest(V("originalRay"))),
        ("original", original), ("generated", T(all_planes,C([-1.]*channels),generated) if retained_planes else generated),
        ("sameRay",call("ray-unchanged", V("currentRay"), V("originalRay"), V("point"))),
        *([("sameRay",T(V("sameRay"),C(True),T(all_footprints,call("complete-observed-ray-unchanged",
            V("currentRay"),V("originalRay"),V("originalCells"),V("source"),V("point")),C(False))))] if retained_planes else []),
        ("observedStack",T(Both(Either(Q("gt",Len(V("currentRay")),C(1)),all_footprints),Q("eq",V("sameRay"),C(False))),
            call("compose-observed-ray",V("currentRay"),V("originalRay"),V("originalCells"),V("source"),V("point"),V("original")),C(None))),
        ("sample", T(V("sameRay"),
            R(values=V("original"), inferred=C(False), inferredReason=C(None), sourceCoordinate=V("point"),
                region=G(V("hit"), "/cell/region", C(None)), revealedMaterial=C(None)),
            T(Q("ne",V("observedStack"),C(None)),
                R(values=G(V("observedStack"),"/values"),inferred=C(False),inferredReason=C(None),
                    sourceCoordinate=T(Q("ne",V("hit"),C(None)),source_position,C(None)),
                    region=G(V("hit"),"/cell/region",C(None)),revealedMaterial=C(None),
                    observedLayerComposition=G(V("observedStack"),"/layers")),
                T(Q("ne", V("hit"), C(None)), warped, T(Q("ne", V("originalHit"), C(None)),
                    R(values=V("generated"), inferred=C(True), inferredReason=C("newly-uncovered-original-foreground"),
                        sourceCoordinate=C(None), region=C(None)),
                    R(values=V("original"), inferred=C(False), inferredReason=C(None), sourceCoordinate=V("point"), region=C(None))))))),
        ("editable", At(G(V("source"), "/locality/editable"), V("pixel"))),
        ("conflict", Both({"op": "not", "value": V("editable")}, Q("ne", G(V("sample"), "/values"), V("original"))))],
        Merge(V("sample"), R(values=T(V("editable"), G(V("sample"), "/values"), V("original")),
            inferred=Both(V("editable"),G(V("sample"),"/inferred")),
            inferredReason=T(V("editable"),G(V("sample"),"/inferredReason"),C(None)),
            **({"nativeChartMethods":T(V("editable"),G(V("sample"),"/nativeChartMethods",C([])),C([]))}
                if local_native is not None else {}),
            **({"registeredPaintProvenance":T(V("editable"),G(V("sample"),"/registeredPaintProvenance",C([])),C([]))}
                if inference_tiles else {}),
            revealedMaterial=T(V("editable"),G(V("sample"),"/revealedMaterial",C(None)),C(None)),
            observedLayerComposition=T(V("editable"),G(V("sample"),"/observedLayerComposition",C(None)),C(None)),
            protectedConflict=V("conflict"), originalPixelRetained={"op": "not", "value": V("editable")}))))
    frame = L([("positions", G(At(G(V("solved"), "/frames"), V("sampleIndex")), "/points")),
        ("cells", call("cells", V("artwork"), V("positions"), G(V("sampled"), "/fields"), V("sampleIndex"))),
        ("pixels", Map(Range(C(0), C(count)), call("sample-pixel", V("cells"), V("originalCells"), V("source"), V("completion"),
            V("completionIndex"), V("pixel")), "pixel"))],
        R(cells=V("cells"), pixels=V("pixels"), protectedConflicts=Len(Filter(V("pixels"), G(V("item"), "/protectedConflict"))),
            inferredPixels=Len(Filter(V("pixels"), G(V("item"), "/inferred"))),
            **({"originalRenderPlanes":Map(Filter(G(V("source"),"/observedOriginalRenderPlanes"),
                Q("ne",G(V("item"),"/sourceSha256",C(None)),C(None))),
                R(region=G(V("item"),"/region"),layer=G(V("item"),"/layer"),sourceSha256=G(V("item"),"/sourceSha256"))),
                "derivedRenderPlanes":Map(Filter(G(V("source"),"/observedOriginalRenderPlanes"),
                    Q("ne",G(V("item"),"/derivedSha256",C(None)),C(None))),
                    R(region=G(V("item"),"/region"),layer=G(V("item"),"/layer"),derivedSha256=G(V("item"),"/derivedSha256"),
                        inverseCalibration=G(V("item"),"/inverseCalibration"))),
                "completeOriginalLayerDomain":G(V("source"),"/completeObservedOriginalLayerDomain",C(False)),
                "completeLayerMaterialDomain":all_planes,
                "completeObservedLayerFootprintDomain":all_footprints} if retained_planes else {}),
            **({"nativeChartCandidateBudgetSaturated":G(V("source"),"/nativeChartCandidates/candidateBudgetSaturated")}
                if local_native is not None else {})))
    define("render-frame", ["artwork", "sampled", "solved", "source", "completion", "originalCells", "sampleIndex", "completionIndex"], frame)
    # Compact actual witnesses survive long-window retention without
    # copying the full per-pixel computational record into the checkpoint.
    any_tag=G(V("item"),"/inferred")
    new_tag=Q("eq",G(V("item"),"/inferredReason",C(None)),C("newly-uncovered-original-foreground"))
    seen=V("acc")
    material_tag=Q("ne",G(V("item"),"/revealedMaterial",C(None)),C(None))
    distinct_exposure=Q("eq",Len(Filter(G(seen,"/revealedPairs"),Both(
        Q("eq",G(V("witness"),"/region"),G(V("item"),"/revealedMaterial/region")),
        Q("eq",G(V("witness"),"/originalOccluder"),G(V("item"),"/revealedMaterial/originalOccluder"))),"witness")),C(0))
    witnesses=Fold(G(V("frame"),"/pixels"),R(index=C(0),first=C(None),newlyUncovered=C(None),newlyUncoveredCount=C(0),
        firstRevealedMaterial=C(None),revealedMaterialCount=C(0),revealedPairs=C([])),R(
        index=Z("add",G(seen,"/index"),C(1)),
        first=T(Both(any_tag,Q("eq",G(seen,"/first"),C(None))),
            R(pixelIndex=G(seen,"/index"),reason=G(V("item"),"/inferredReason")),G(seen,"/first")),
        newlyUncovered=T(Both(any_tag,new_tag,Q("eq",G(seen,"/newlyUncovered"),C(None))),G(seen,"/index"),G(seen,"/newlyUncovered")),
        newlyUncoveredCount=Z("add",G(seen,"/newlyUncoveredCount"),T(Both(any_tag,new_tag),C(1),C(0))),
        firstRevealedMaterial=T(Both(any_tag,material_tag,Q("eq",G(seen,"/firstRevealedMaterial"),C(None))),
            Merge(G(V("item"),"/revealedMaterial"),R(pixelIndex=G(seen,"/index"))),G(seen,"/firstRevealedMaterial")),
        revealedMaterialCount=Z("add",G(seen,"/revealedMaterialCount"),T(Both(any_tag,material_tag),C(1),C(0))),
        revealedPairs=T(Both(any_tag,material_tag,distinct_exposure),
            Concat(G(seen,"/revealedPairs"),List(Merge(G(V("item"),"/revealedMaterial"),R(pixelIndex=G(seen,"/index"))))),
            G(seen,"/revealedPairs"))))
    probes=inference_policy.get("retainProvenancePixels",())
    if probes:
        audit_pins=[{"chartId":tile["chartId"],"digests":sorted({pin["mediaSha256"] for pin in tile["pins"].values()})}
                    for tile in inference_tiles]
        sources={"op":"unique","value":_flat(Map(Filter(C(audit_pins),Q("in",G(V("item"),"/chartId"),V("charts"))),
                    G(V("item"),"/digests")))}
        proof=L([("entry",At(G(V("frame"),"/pixels"),V("pixelIndex"))),
                ("materials",G(V("entry"),"/registeredPaintProvenance",C([]))),
                ("charts",Map(V("materials"),G(V("item"),"/chartId")))],
            R(pixelIndex=V("pixelIndex"),values=G(V("entry"),"/values"),materials=V("materials"),
                evidenceSha256=sources,inferred=G(V("entry"),"/inferred"),
                protectedOriginal=G(V("entry"),"/originalPixelRetained"),isOriginalObservation=C(False)))
        paint_probes={"registeredPaintProbes":Map(C(probes),proof,"pixelIndex")}
    else:
        paint_probes={}
    define("frame-provenance",["frame","index","reappearanceRequests"],L([
        ("witnesses",witnesses),
        ("reappearance",Map(Filter(V("reappearanceRequests"),Q("eq",G(V("item"),"/frame"),V("index"))),
            L([("address",G(V("item"),"/pixelIndex")),
                ("actual",G(At(G(V("frame"),"/pixels"),V("address")),"/revealedMaterial",C(None)))],
                T(Q("ne",V("actual"),C(None)),Merge(V("actual"),R(pixelIndex=V("address"))),C(None))))),
    ],R(schema=C("asterion.native-artwork-frame-provenance/1"),frame=V("index"),
        reappearanceProbes=Filter(V("reappearance"),Q("ne",V("item"),C(None))),
        inferredPixels=G(V("frame"),"/inferredPixels"),protectedConflicts=G(V("frame"),"/protectedConflicts"),
        firstInferred=G(V("witnesses"),"/first"),firstNewlyUncovered=G(V("witnesses"),"/newlyUncovered"),
        newlyUncoveredPixels=G(V("witnesses"),"/newlyUncoveredCount"),
        firstRevealedMaterial=G(V("witnesses"),"/firstRevealedMaterial"),
        revealedMaterialWitnesses=G(V("witnesses"),"/revealedPairs"),
        newlyRevealedMaterialPixels=G(V("witnesses"),"/revealedMaterialCount"),completionIsCanonicalObservation=C(False),
        **({"independentlyObservedOriginalRenderPlanes":G(V("frame"),"/originalRenderPlanes"),
            "completeOriginalLayerDomain":G(V("frame"),"/completeOriginalLayerDomain"),
            "independentlyReconstructedRenderPlanes":G(V("frame"),"/derivedRenderPlanes"),
            "completeLayerMaterialDomain":G(V("frame"),"/completeLayerMaterialDomain"),
            "completeObservedLayerFootprintDomain":G(V("frame"),"/completeObservedLayerFootprintDomain")} if retained_planes else {}),
        **({"registeredPaintPixels":Len(Filter(G(V("frame"),"/pixels"),Q("gt",
             Len(G(V("item"),"/registeredPaintProvenance",C([]))),C(0)))),
            "registeredPaintCharts":{"op":"unique","value":_flat(Map(G(V("frame"),"/pixels"),
                Map(G(V("item"),"/registeredPaintProvenance",C([])),G(V("witness"),"/chartId"),"witness")))},
            "registeredPaintSourceViews":{"op":"unique","value":_flat(_flat(Map(G(V("frame"),"/pixels"),
                Map(G(V("item"),"/registeredPaintProvenance",C([])),G(V("witness"),"/contributingViews"),"witness"))))}}
            if inference_tiles else {}),**paint_probes,
        **({"sourceChartMaterialHypothesisPixels":Len(Filter(G(V("frame"),"/pixels"),
                Q("gt",Len(G(V("item"),"/nativeChartMethods",C([]))),C(0)))),
            "sourceChartNoncollinearHypothesisPixels":Len(Filter(G(V("frame"),"/pixels"),
                Q("in",C("noncollinear-source-chart"),G(V("item"),"/nativeChartMethods",C([]))))),
            "sourceChartRepeatedPatternHypothesisPixels":Len(Filter(G(V("frame"),"/pixels"),
                Q("in",C("repeated-observed-source-pattern"),G(V("item"),"/nativeChartMethods",C([]))))),
            "nativeChartCandidateBudgetSaturated":G(V("frame"),"/nativeChartCandidateBudgetSaturated")}
            if local_native is not None else {}))))
    if local_native is not None:
        namespace,operation=local_native
        local_cells=call("cells",V("artwork"),G(At(G(V("solved"),"/frames"),V("time")),"/points"),
            G(V("sampled"),"/fields"),V("time"))
        define("prepare-window-native-chart-paint",["artwork","sampled","solved","source","originalCells","first","count"],
            G(native_invocation(namespace,operation,R(source=R(pixels=G(V("source"),"/pixels"),locality=G(V("source"),"/locality")),
                originalCells=V("originalCells"),frames=Map(Range(V("first"),Z("add",V("first"),V("count"))),local_cells,"time"))),"/result/frames"))
    def chart_prep(first,length):
        if local_native is None:
            return C([])
        hypothesis=call("prepare-window-native-chart-paint",V("artwork"),V("sampled"),V("solved"),V("source"),V("originalCells"),
            first,length)
        return T(all_planes,Map(Range(C(0),length),R(rows=C([]),candidateBudgetSaturated=C(False))),hypothesis) if retained_planes else hypothesis
    frame_at = lambda index, local: call("render-frame", V("artwork"), V("sampled"), V("solved"),
        Merge(V("source"),R(nativeChartCandidates=At(V("windowNativeChart"),local))) if local_native is not None else V("source"),
        V("completion"), V("originalCells"), index, local)
    protected = lambda rendered: Require(Q("eq", _sum(Map(rendered, G(V("item"), "/protectedConflicts"))), C(0)), C(True),
        "actual-planar-motion-cannot-overwrite-protected-original-pixels")
    raster_values = lambda rendered: _flat(Map(Range(C(0), C(channels)),
        _flat(Map(rendered, Map(G(V("frame"), "/pixels"), At(G(V("item"), "/values"), V("channel"))), "frame")), "channel"))
    supported = Require(_all(G(V("sampled"), "/fields"), Q("in", G(V("item"), "/effect"),
        C(["displacement", "soft-trajectory", "hard-contact", "force", "opacity", "flow", "pigment"]))),
        C(True), "every-selected-artwork-field-has-an-actual-realization")
    completion_padding=At(G(V("completion"), "/values"), Z("add",
        Z("mul", Z("add", Z("mul", V("channel"), C(frames)), V("local")), C(count)), V("pixel")))
    padding = Map(Range(C(0), C(count)), T(all_planes,At(G(V("source"),"/pixels/values"),
        Z("add",Z("mul",V("channel"),C(count)),V("pixel"))),completion_padding) if retained_planes else completion_padding, "pixel")
    real_values = Map(G(At(V("measured"), V("local")), "/pixels"), At(G(V("item"), "/values"), V("channel")))
    window_values = _flat(Map(Range(C(0), C(channels)),
        _flat(Map(Range(C(0), C(frames)), T(Q("lt", V("local"), V("real")), real_values, padding), "local")), "channel"))
    # Retain exact material-coordinate evidence for every revealed sample,
    # not just the first witness or one example per region pair. A sealed
    # native window consumer compares only newly committed actual output.
    stack_samples=Filter(V("samples"),Q("ne",G(V("item"),"/isolatedBackingStack",C(None)),C(None)))
    def ray_cells_for(cells):
        return Map(cells,R(region=G(V("item"),"/region"),layer=G(V("item"),"/layer"),
            points=G(V("item"),"/points"),original=G(V("item"),"/original"),flow=G(V("item"),"/flow"),
            surfaceOpacity=G(V("item"),"/opacity"),pigmentCount=Len(G(V("item"),"/pigment")),
            **({"pigmentLaws":Map(G(V("item"),"/pigment"),R(value=G(V("law"),"/value"),units=G(V("law"),"/units"),
                operator=G(V("law"),"/operator"),boundary=G(V("law"),"/boundary"),composition=G(V("law"),"/composition")),"law")}
                if retained_planes and mixed_original else {})))
    ray_cells=ray_cells_for(G(V("actualFrame"),"/cells"))
    current_frame=Z("add",V("origin"),V("local"))
    heldout=[] if material_policy is None else [
        {key:r[key] for key in ("artworkSha256","frame","frameDelay","totalFrames")} for r in material_policy.get("heldOutRayTraces",())]
    heldout_frame=Q("gt",Len(Filter(C(heldout),Both(
        Q("eq",G(V("item"),"/artworkSha256"),G(V("source"),"/sourceSha256")),
        Q("eq",G(V("item"),"/frame"),current_frame),
        Q("eq",G(V("item"),"/totalFrames"),G(V("source"),"/materialClock/totalFrames",C(None))),
        Q("eq",G(V("item"),"/frameDelay"),G(V("source"),"/materialClock/frameDelay",C(None)))))),C(0)) if heldout else C(False)
    ray_geometry={"rayCells":T(Either(Q("gt",Len(stack_samples),C(0)),heldout_frame),ray_cells,C([]))} if stack_version else {}
    material_samples=C(None)
    if material_policy is not None:
        material_samples=R(schema=C("asterion.native-artwork-revealed-material-samples/2" if composite_receipts
            else "asterion.native-artwork-revealed-material-samples/1"),
            sourceSha256=G(V("source"),"/sourceSha256"),
            **({"originalRayCells":ray_cells_for(V("originalCells"))} if mixed_original else {}),
            **({"sequenceClock":G(V("source"),"/materialClock")} if heldout else {}),
            frames=Map(Range(C(0),V("real")),L([
                ("actualFrame",At(V("measured"),V("local"))),
                ("samples",Filter(Map(Range(C(0),C(count)),L([
                    ("sample",G(At(G(V("actualFrame"),"/pixels"),V("pixel")),"/revealedMaterial",C(None)))],
                    T(Q("eq",V("sample"),C(None)),C(None),Merge(V("sample"),R(pixelIndex=V("pixel"))))),"pixel"),
                    Q("ne",V("item"),C(None)))),
            ],R(frame=Z("add",V("origin"),V("local")),sampleCount=Len(V("samples")),samples=V("samples"),**ray_geometry)),"local"))
    define("render-window", ["artwork", "sampled", "solved", "source", "completion", "origin"], L([
        ("real", T(Q("le", Z("add", V("origin"), C(frames)), G(V("sampled"), "/frameCount")), C(frames),
            Z("sub", G(V("sampled"), "/frameCount"), V("origin")))),
        ("extent", Require(Both(Q("ge", V("origin"), C(0)), Q("gt", V("real"), C(0)),
            Q("eq", G(V("source"), "/pixels/shape"), C([1, channels, height, width])),
            Q("eq", G(V("completion"), "/shape"), C([1, channels, frames, height, width])),
            G(V("solved"), "/converged")), C(True), "exact-global-trajectory-and-local-completion-window")),
        ("supported", supported),
        ("originalCells", call("cells", V("artwork"), call("rest", V("artwork")), C([]), C(0))),
        *([("source",enrich_planes)] if retained_planes else []),
        ("windowNativeChart",chart_prep(V("origin"),V("real"))),
        ("measured", Map(Range(C(0), V("real")), frame_at(Z("add", V("origin"), V("local")), V("local")), "local")),
        ("protected", protected(V("measured"))),
        ("values", window_values),
    ], R(media=R(shape=C([1, channels, frames, height, width]), values=V("values")),
        inspection=At(V("measured"), C(0)), inferredPixels=_sum(Map(V("measured"), G(V("item"), "/inferredPixels"))),
        frameProvenance=Map(Range(C(0),V("real")),call("frame-provenance",At(V("measured"),V("item")),Z("add",V("origin"),V("item")),
            G(V("source"),"/reappearanceProbes",C([])))),
        materialSamples=material_samples)))
    define("render-terminal", ["artwork", "sampled", "solved", "source", "completion"], L([
        ("originalCells", call("cells", V("artwork"), call("rest", V("artwork")), C([]), C(0))),
        *([("source",enrich_planes)] if retained_planes else []),
        ("windowNativeChart",chart_prep(G(V("sampled"),"/frameCount"),C(1))),
        ("exact", Require(Q("eq", G(V("completion"), "/shape"), C([1, channels, 1, height, width])),
            C(True), "one-retained-appearance-completion-at-the-exact-terminal-check"))],
        frame_at(G(V("sampled"), "/frameCount"), C(0))))
    define("render", ["artwork", "sampled", "solved", "source", "completion"], L([
        ("extent", Require(Both(Q("eq", G(V("source"), "/pixels/shape"), C([1, channels, height, width])),
            Q("eq", G(V("completion"), "/shape"), C([1, channels, frames, height, width])), G(V("solved"), "/converged")), C(True),
            "actual-complete-source-and-temporal-pixel-extent-with-converged-contacts")),
        ("supported", supported),
        ("originalCells", call("cells", V("artwork"), call("rest", V("artwork")), C([]), C(0))),
        *([("source",enrich_planes)] if retained_planes else []),
        ("windowNativeChart",chart_prep(C(0),C(frames))),
        ("rendered", Map(Range(C(0), C(frames)), frame_at(V("sampleIndex"), V("sampleIndex")), "sampleIndex")),
        ("windowNativeChart",chart_prep(C(frames),C(1))),
        ("inspectionEnd", frame_at(C(frames), C(0))),
        ("protected", protected(V("rendered")))],
        R(media=R(shape=C([1, channels, frames, height, width]), values=raster_values(V("rendered"))),
            frames=V("rendered"), sourceSha256=G(V("source"), "/sourceSha256"), sampling=C("inverse-planar-barycentric-with-observed-premultiplied-bilinear-footprint"),
            inspection=R(start=At(V("rendered"),C(0)),end=V("inspectionEnd"),endpointIsPlaybackFrame=C(False),
                inferredEndpointCompletion=C("wrapped-inference-only; unknown-as-independent-seam-evidence")),
            boundary=C("out-of-source-or-occluded-sample-needs-owned-inferred-completion"),
            protectedOriginalPixels=C("exact-input-values"), inferredPixels=_sum(Map(V("rendered"), G(V("item"), "/inferredPixels"))),
            completionAuthority=C("task-local-owned-generated-pixels; never-hidden-canonical-observations"),
            independentAppearanceAndTemporalVerification=C("required"))))
