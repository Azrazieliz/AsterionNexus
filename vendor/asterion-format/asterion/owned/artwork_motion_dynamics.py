"""Owned planar mechanical realization of actual retargeted Motion laws.

Generalized coordinates are image coordinates with explicitly supplied metric
and force units. The path needs no spatial mesh, rig or inferred camera. It
uses the same bounded XPBD/implicit-force and periodic shooting/boundary
substrate as other native mechanics, with actual 2D contact expressions.
"""
from __future__ import annotations

from ..knowledge_providers import C, V, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len, Merge, Concat, Both, Either, Require, Range
from ..knowledge_motion import _rational
from .production_native import native_invocation
from .resolver import object_schema


def dynamics_schema(limits):
    number = {"type": "number", "maxDigits": 20}
    positive = {**number, "minimum": 1e-12}
    nonnegative = {**number, "minimum": 0}
    integer = {"type": "integer", "minimum": 0, "maxDigits": 20}
    label = {"type": "string", "minLength": 1, "maxLength": limits["label_bytes"]}
    arr = lambda row, maximum, minimum=0: {"type": "array", "items": row, "minItems": minimum, "maxItems": maximum}
    point = object_schema({"region": label, "point": integer})
    evidence = arr(label, limits["evidence"], 1)
    actuator=object_schema({"region":label,"point":integer,"coordinateUnit":{"const":"px"},
        "velocityUnit":{"const":"px/s"},"forceUnit":{"const":"image-coordinate-load"},
        "maximumForce":positive,"positionTolerance":positive,"velocityTolerance":positive,"evidence":evidence})
    result=object_schema({"inverseMass": arr(positive, limits["total_points"] * 2, 2),
        "initialVelocity": arr(number, limits["total_points"] * 2, 2), "damping": nonnegative,
        "stateScale": arr(positive, limits["total_points"] * 4, 4), "forceScale": arr(positive, limits["total_points"] * 2, 2),
        "elasticEdges": arr(object_schema({"left": point, "right": point, "compliance": nonnegative,
            "residualScale": positive, "continuousTolerance": nonnegative, "evidence": evidence}), limits["contacts"]),
        "correctionActuators":arr(actuator,limits["total_points"]),"evidence": evidence})
    # Legacy physical plans remain usable without carrying an actuator.
    result["required"].remove("correctionActuators")
    return result



def functions(namespace, operation, policy, observe_force_window=None, observe_feedback_curve=None, verify_source_topology=False):
    from .artwork_motion_native import _all, _flat
    result = {}
    define = lambda name, parameters, body: result.update({"artwork." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call("artwork." + name, *args)
    constant = lambda value: R(op=C("constant"), value=value)
    operator = lambda name, *args: R(op=C(name), args=List(*args))
    coordinate = lambda index: R(op=C("coordinate"), index=index)
    fields = G(V("sampled"), "/fields")
    receiver = R(kind=C("supplied-native-state"), digest={"op": "digest", "domain": "motion-receiver-state/v1", "value": V("receiver")})
    q_digest = {"op": "digest", "domain": "motion-receiver-q/v1", "value": G(V("receiver"), "/qBinding")}
    channels = G(V("field"), "/coordinateBinding/indices")
    native_force_fields = Filter(fields, Q("in", G(V("item"), "/effect"), C(["force", "soft-trajectory", "hard-contact"])))
    selected_units = lambda role: Map(channels, At(G(V("receiver"), "/qBinding/" + role), V("item")))
    checked = Map(native_force_fields, Require(Both(
        Q("eq", G(V("field"), "/coordinateBinding/scope"), C("receiver-native")), Q("eq", G(V("field"), "/receiver"), receiver),
        Q("eq", G(V("field"), "/coordinateBinding/sourceBinding/qBindingDigest"), q_digest),
        Q("eq", G(V("field"), "/coordinateBinding/sourceBinding/coordinateUnits"), selected_units("coordinateUnits")),
        Q("eq", G(V("field"), "/coordinateBinding/sourceBinding/velocityUnits"), selected_units("velocityUnits")),
        Q("eq", G(V("field"), "/coordinateBinding/sourceBinding/forceUnits"), selected_units("forceUnits"))),
        V("field"), "actual-coupled-planar-force-coordinate-and-authority-scope"), "field")
    force_rows = _flat(Map(V("checked"), Map(Range(C(0), Len(G(V("field"), "/forceExpressions"))),
        R(index=At(channels, V("axis")), expression=At(G(V("field"), "/forceExpressions"), V("axis"))), "axis"), "field"))
    forces = Map(Range(C(0), V("extent")), R(op=C("add"), args=Concat(List(constant(C(0.0))),
        Map(Filter(V("forceRows"), Q("eq", G(V("item"), "/index"), V("index"))), G(V("item"), "/expression")))), "index")
    static_constraint = R(id=G(V("row"), "/id"), kind=T(Q("eq", G(V("row"), "/kind"), C("halfspace")), C("nonnegative"), C("equal")),
        compliance=C(0.0), residualScale=C(policy["contactTolerance"]), continuousTolerance=C(policy["contactTolerance"]), unit=C("px"),
        expression=operator("sub", R(op=C("add"), args=Map(Range(C(0), V("extent")),
            operator("mul", constant(At(G(V("row"), "/coefficients"), V("index"))), coordinate(V("index"))), "index")), constant(G(V("row"), "/right"))),
        source=G(V("row"), "/source"))
    define("point-index", ["artwork", "point"], L([("region", call("region", V("artwork"), G(V("point"), "/region")))],
        Require(Both(Q("ge", G(V("point"), "/point"), C(0)), Q("lt", G(V("point"), "/point"), Len(G(V("region"), "/points")))),
            Z("add", G(V("region"), "/pointOffset"), G(V("point"), "/point")), "actual-elastic-artwork-point")))
    edge = L([("a", call("point-index", V("artwork"), G(V("edge"), "/left"))),
        ("b", call("point-index", V("artwork"), G(V("edge"), "/right"))),
        ("length", Call("style.norm", Call("style.sub", At(V("points"), V("a")), At(V("points"), V("b"))))),
        ("differences", Map(C([0, 1]), operator("sub", coordinate(Z("add", Z("mul", V("a"), C(2)), V("axis"))),
            coordinate(Z("add", Z("mul", V("b"), C(2)), V("axis")))), "axis"))],
        Require(Q("gt", V("length"), C(0.0)), R(id=Concat(C("artwork-elastic:"), {"op": "digest", "domain": "owned-artwork-elastic/v1", "value": V("edge")}),
            kind=C("equal"), compliance=G(V("edge"), "/compliance"), residualScale=G(V("edge"), "/residualScale"),
            continuousTolerance=G(V("edge"), "/continuousTolerance"), unit=C("px"), source=V("edge"),
            expression=operator("sub", operator("sqrt", R(op=C("add"), args=Map(V("differences"), operator("mul", V("item"), V("item"))))),
                constant(V("length")))), "actual-nondegenerate-planar-rest-length"))

    # Displacements remain continuous source laws. They are added in one
    # coordinate equation, never integrated as ordered successive warps.
    field = V("field")
    regional = Q("eq", G(field, "/nativeDriver/retarget/valueKind"), C("regional-offset"))
    targets = T(regional, Map(G(field, "/transfer/targetLocators"), G(V("item"), "/index")),
        T(Q("gt", Len(G(field, "/mapping/targetPoints")), C(0)), G(field, "/mapping/targetPoints"), Range(C(0), Len(G(V("region"), "/points")))))
    phase = At(G(field, "/phaseExpressions"), T(regional, Z("add", Z("mul", V("targetIndex"), C(2)), V("axis")), V("axis")))
    displacement_rows = _flat(Map(Filter(fields, Q("eq", G(V("item"), "/effect"), C("displacement"))), L([
        ("region", call("region", V("artwork"), G(field, "/mapping/region"))), ("targets", targets)],
        _flat(Map(Range(C(0), Len(V("targets"))), L([("point", At(V("targets"), V("targetIndex"))),
            ("weight", call("weight", G(field, "/nativeDriver"), G(At(G(V("region"), "/points"), V("point")), "/coordinate")))],
            Map(C([0, 1]), R(index=Z("add", Z("mul", Z("add", G(V("region"), "/pointOffset"), V("point")), C(2)), V("axis")),
                expression=operator("mul", constant(V("weight")), G(phase, "/value")), combination=G(field, "/nativeDriver/composition", C("exclusive")),
                source=R(pin=G(field, "/source"), driver=G(field, "/id"))), "axis")), "targetIndex"))), "field"))
    displaced = Map({"op": "unique", "value": Map(V("displacements"), G(V("item"), "/index"))},
        L([("members", Filter(V("displacements"), Q("eq", G(V("item"), "/index"), V("index"))))],
            Require(Either(Q("le", Len(V("members")), C(1)), _all(V("members"), Q("eq", G(V("item"), "/combination"), C("additive")))),
                R(id=Concat(C("artwork-displacement:"), {"op": "digest", "domain": "owned-artwork-displacement/v1", "value": V("index")}),
                    kind=C("equal"), compliance=C(0.0), residualScale=C(policy["contactTolerance"]), continuousTolerance=C(policy["contactTolerance"]), unit=C("px"),
                    expression=operator("sub", coordinate(V("index")), R(op=C("add"), args=Concat(List(constant(At(V("rest"), V("index")))),
                        Map(V("members"), G(V("item"), "/expression"))))), source=Map(V("members"), G(V("item"), "/source"))),
                "actual-additive-continuous-planar-displacement-authority")), "index")
    def span_dt(end_index,sampled=V("sampled")):
        clock=G(sampled,"/times")
        return _rational(At(clock,end_index),offset=_rational(At(clock,Z("sub",end_index,C(1))),scale=C(-1)),floating=True)

    target=V("target")
    define("correction-actuator",["artwork","target"],L([
        ("dynamics",G(V("artwork"),"/dynamics")),
        ("region",call("region",V("artwork"),G(target,"/region"))),
        ("matches",Filter(G(V("dynamics"),"/correctionActuators",C([])),Both(
            Q("eq",G(V("item"),"/region"),G(target,"/region")),Q("eq",G(V("item"),"/point"),G(target,"/point"))))),
        ("actuator",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"one-enrolled-planar-actuator-per-controlled-point"),C(0))),
    ],Require(Both(Q("eq",Q("in",G(target,"/point"),G(V("region"),"/anchors")),C(False)),
        Q("eq",G(V("actuator"),"/coordinateUnit"),C("px")),Q("eq",G(V("actuator"),"/velocityUnit"),C("px/s")),
        Q("eq",G(V("actuator"),"/forceUnit"),C("image-coordinate-load")),
        Q("gt",G(V("actuator"),"/maximumForce"),C(0.0)),Q("gt",G(V("actuator"),"/positionTolerance"),C(0.0)),
        Q("le",G(V("actuator"),"/positionTolerance"),C(policy["maximumDisplacement"])),
        Q("gt",G(V("actuator"),"/velocityTolerance"),C(0.0)),
        Q("gt",Len(G(V("actuator"),"/evidence")),C(0)),
        _all(G(V("actuator"),"/evidence"),Q("in",V("item"),G(V("dynamics"),"/evidence")))),
        V("actuator"),"bounded-unanchored-native-planar-actuator-with-enrolled-force-units-and-evidence")))

    axis=V("axis");point=G(target,"/globalPoint");knot=G(target,"/frame")
    coordinate_index=Z("add",Z("mul",point,C(2)),axis)
    previous_pose=At(G(V("priorSolved"),"/frames"),knot)
    position_delta=A("sub",At(G(target,"/position"),axis),At(At(G(previous_pose,"/points"),point),axis))
    velocity_delta=A("sub",At(G(target,"/velocity"),axis),At(G(previous_pose,"/velocity"),coordinate_index))
    knots=_flat(Map(V("targets"),L([("actuator",call("correction-actuator",V("artwork"),target))],
        _flat(Map(C([0,1]),L([("delta",position_delta),("velocityDelta",velocity_delta)],
            List(R(frame=knot,index=coordinate_index,offset=V("delta")),
                R(frame=Z("sub",knot,C(1)),index=coordinate_index,offset=A("sub",V("delta"),A("mul",span_dt(knot),V("velocityDelta")))))), "axis"))), "target"))
    # Sparse desired displacement. The endpoint and its predecessor are
    # zero offsets so backward-difference kinematics give a zero terminal
    # velocity perturbation without a post-solve splice.
    define("correction-offset",["knots","edit","frame","index"],L([
        ("matching",Filter(V("knots"),Both(Q("eq",G(V("item"),"/frame"),V("frame")),Q("eq",G(V("item"),"/index"),V("index"))))),
        ("offset",T(Q("eq",Len(V("matching")),C(0)),C(0.0),G(At(V("matching"),C(0)),"/offset")))],
        Require(Both(_all(V("matching"),Q("eq",G(V("item"),"/offset"),V("offset"))),
            T(Either(Q("le",V("frame"),G(V("edit"),"/firstFrame")),
                Q("ge",V("frame"),Z("sub",G(V("edit"),"/lastFrameExclusive"),C(1)))),
                Q("eq",V("offset"),C(0.0)),C(True))),V("offset"),"compatible-exact-target-knots-and-closed-planar-actuator-cuts")))
    define("correction-dv",["knots","sampled","edit","frame","index"],T(Q("le",V("frame"),G(V("edit"),"/firstFrame")),C(0.0),
        A("div",A("sub",call("correction-offset",V("knots"),V("edit"),V("frame"),V("index")),
            call("correction-offset",V("knots"),V("edit"),Z("sub",V("frame"),C(1)),V("index"))),span_dt(V("frame")))))

    controlled=Filter(V("targets"),Q("eq",G(V("item"),"/globalPoint"),Z("div",V("index"),C(2))))
    loading=L([("selected",controlled)],T(Q("eq",Len(V("selected")),C(0)),C(0.0),L([
        ("actuator",call("correction-actuator",V("artwork"),At(V("selected"),C(0)))),
        ("current",call("correction-dv",V("knots"),V("sampled"),V("edit"),V("step"),V("index"))),
        ("old",call("correction-dv",V("knots"),V("sampled"),V("edit"),Z("sub",V("step"),C(1)),V("index"))),
        ("damped",A("mul",A("exp",A("neg",A("mul",G(V("dynamics"),"/damping"),V("dt")))),V("old"))),
        ("load",A("div",A("sub",V("current"),V("damped")),A("mul",V("dt"),At(G(V("dynamics"),"/inverseMass"),V("index"))))),
    ],A("mul",V("gain"),V("load")))))
    point_command=Map(C([0,1]),At(V("command"),coordinate_index),"axis")
    command=L([("dt",span_dt(V("step")))],Map(Range(C(0),V("extent")),loading,"index"))
    def at_cut(frame):
        return Either(Q("le",frame,G(V("edit"),"/firstFrame")),
            Q("ge",frame,Z("sub",G(V("edit"),"/lastFrameExclusive"),C(1))))
    original_knot=V("originalKnot")
    other_knot=V("otherKnot")
    keys=lambda row:R(frame=G(row,"/frame"),index=G(row,"/index"))
    compatible=_all(V("knots"),Both(
        T(at_cut(G(original_knot,"/frame")),Q("eq",G(original_knot,"/offset"),C(0.0)),C(True)),
        _all(Filter(V("knots"),Q("eq",keys(original_knot),keys(other_knot)),"otherKnot"),
            Q("eq",G(original_knot,"/offset"),G(other_knot,"/offset")),"otherKnot")),"originalKnot")
    define("propose-correction-direction",["artwork","sampled","targets","edit","priorSolved","gain"],L([
        ("dynamics",G(V("artwork"),"/dynamics")),
        ("extent",Z("mul",G(V("artwork"),"/pointCount"),C(2))),
        ("authority",Require(Both(Q("eq",Len(G(V("priorSolved"),"/frames")),Len(G(V("sampled"),"/times"))),
            Q("eq",Len(G(V("dynamics"),"/inverseMass")),V("extent")),
            _all(G(V("dynamics"),"/inverseMass"),Q("gt",V("item"),C(0.0))),
            Q("ge",G(V("dynamics"),"/damping"),C(0.0)),Q("gt",V("gain"),C(0.0)),Q("le",V("gain"),C(1.0))),
            C(True),"actual-physical-parent-clock-and-positive-diagonal-image-metric")),
        ("knots",knots),("compatible",compatible),
    ],R(compatible=V("compatible"),loads=T(V("compatible"),R(firstStep=Z("add",G(V("edit"),"/firstFrame"),C(1)),
        lastStep=G(V("edit"),"/lastFrameExclusive"),
        values=Map(Range(Z("add",G(V("edit"),"/firstFrame"),C(1)),Z("add",G(V("edit"),"/lastFrameExclusive"),C(1))),
            command,"step"),
        method=C("closed-sparse-kinematic-knot-diagonal-mass-damping-feed-forward"),
        forceUnit=C("image-coordinate-load"),authority=C("bounded-enrolled-actuators-not-original-Motion-law"),
        continuousLoadTransferProved=C(False)),C(None)))))
    define("correction-direction",["artwork","sampled","targets","edit","priorSolved","gain"],L([
        ("direction",call("propose-correction-direction",V("artwork"),V("sampled"),V("targets"),V("edit"),V("priorSolved"),V("gain"))),
    ],Require(G(V("direction"),"/compatible"),G(V("direction"),"/loads"),"compatible-exact-target-knots-and-closed-planar-actuator-cuts")))

    def active_load(values,step,extent):
        # A retained step is numerically untouched if the new patch is zero.
        return T(T(Q("eq",values,C(None)),C(False),Both(Q("ge",step,G(values,"/firstStep")),
            Q("le",step,G(values,"/lastStep")))),
            At(G(values,"/values"),Z("sub",step,G(values,"/firstStep"))),Map(Range(C(0),extent),C(0.0)))
    define("actual-correction-load-at-step",["loads","step","extent"],active_load(V("loads"),V("step"),V("extent")))
    def admit_loads(loads):
        return Both(Q("ge",G(loads,"/firstStep"),C(1)),Q("ge",G(loads,"/lastStep"),G(loads,"/firstStep")),
            Q("lt",G(loads,"/lastStep"),Len(G(V("sampled"),"/times"))),
            Q("eq",G(loads,"/forceUnit"),C("image-coordinate-load")),
            Q("eq",G(loads,"/authority"),C("bounded-enrolled-actuators-not-original-Motion-law")),
            Q("eq",Len(G(loads,"/values")),Z("add",Z("sub",G(loads,"/lastStep"),G(loads,"/firstStep")),C(1))),
            _all(G(loads,"/values"),Q("eq",Len(V("item")),V("extent"))))
    admitted_command=Both(
        _all(Range(C(0),V("extent")),Either(Q("eq",At(V("command"),V("item")),C(0.0)),
            Q("gt",Len(Filter(V("targets"),Q("eq",G(V("target"),"/globalPoint"),Z("div",V("item"),C(2))),"target")),C(0)))),
        _all(V("targets"),Q("le",Call("style.norm",point_command),
            G(call("correction-actuator",V("artwork"),target),"/maximumForce")),"target"))
    define("combined-physical-correction-candidate",["artwork","sampled","targets","prior","update"],L([
        ("extent",Z("mul",G(V("artwork"),"/pointCount"),C(2))),
        ("authority",Require(Both(T(Q("eq",V("prior"),C(None)),C(True),admit_loads(V("prior"))),admit_loads(V("update"))),
            C(True),"actual-signed-native-physical-command-incidence")),
        ("first",T(Q("eq",V("prior"),C(None)),G(V("update"),"/firstStep"),
            T(Q("le",G(V("prior"),"/firstStep"),G(V("update"),"/firstStep")),G(V("prior"),"/firstStep"),G(V("update"),"/firstStep")))),
        ("last",T(Q("eq",V("prior"),C(None)),G(V("update"),"/lastStep"),
            T(Q("ge",G(V("prior"),"/lastStep"),G(V("update"),"/lastStep")),G(V("prior"),"/lastStep"),G(V("update"),"/lastStep")))),
        ("loads",Map(Range(V("first"),Z("add",V("last"),C(1))),L([
            ("older",active_load(V("prior"),V("step"),V("extent"))),("fresh",active_load(V("update"),V("step"),V("extent"))),
            ("command",Map(Range(C(0),V("extent")),L([
                ("oldValue",At(V("older"),V("index"))),("delta",At(V("fresh"),V("index")))],
                T(Q("eq",V("delta"),C(0.0)),V("oldValue"),
                    T(Q("eq",V("oldValue"),C(0.0)),V("delta"),A("add",V("oldValue"),V("delta"))))),"index")),
        ],R(admitted=admitted_command,values=V("command"))),"step")),
    ],R(admitted=_all(V("loads"),G(V("item"),"/admitted")),loads=R(firstStep=V("first"),lastStep=V("last"),
        values=Map(V("loads"),G(V("item"),"/values")),
        method=C("retained-signed-physical-commands-plus-closed-local-perturbation"),forceUnit=C("image-coordinate-load"),
        authority=C("bounded-enrolled-actuators-not-original-Motion-law"),continuousLoadTransferProved=C(False),
        priorCommandDigest={"op":"digest","domain":"owned-planar-physical-command/v1","value":V("prior")}))))
    def require_admitted(candidate,code):
        return L([("loadCandidate",candidate)],Require(G(V("loadCandidate"),"/admitted"),G(V("loadCandidate"),"/loads"),code))
    define("merge-physical-correction-loads",["artwork","sampled","targets","prior","update"],
        require_admitted(call("combined-physical-correction-candidate",V("artwork"),V("sampled"),V("targets"),V("prior"),V("update")),
            "combined-planar-actuator-loads-preserve-authority-and-fit-enrolled-resultant"))
    define("correction-loads",["artwork","sampled","targets","edit","priorSolved"],
        require_admitted(call("combined-physical-correction-candidate",V("artwork"),V("sampled"),V("targets"),C(None),
            call("correction-direction",V("artwork"),V("sampled"),V("targets"),V("edit"),V("priorSolved"),C(1.0))),
            "actual-planar-command-resultant-within-enrolled-load-limit"))
    define("prepare-physical-correction-loads",["artwork","sampled","targets","edit","priorSolved","priorLoads"],L([
        ("updatedTargets",call("admit-targets",V("artwork"),V("sampled"),G(V("edit"),"/kinematicTargets"),V("edit"))),
        ("actualUpdate",call("correction-loads",V("artwork"),V("sampled"),V("updatedTargets"),V("edit"),V("priorSolved"))),
    ],call("merge-physical-correction-loads",V("artwork"),V("sampled"),V("targets"),V("priorLoads"),V("actualUpdate"))))

    point_value=At(G(V("pose"),"/points"),point)
    measured_velocity=Map(C([0,1]),At(G(V("pose"),"/velocity"),coordinate_index),"axis")
    define("physical-target-measurements",["artwork","targets","solved"],L([
        ("checks",Map(V("targets"),L([
            ("actuator",call("correction-actuator",V("artwork"),target)),
            ("pose",At(G(V("solved"),"/frames"),knot)),
            ("positionError",Call("style.norm",Call("style.sub",point_value,G(target,"/position")))),
            ("velocityError",Call("style.norm",Call("style.sub",measured_velocity,G(target,"/velocity"))))],
            R(region=G(target,"/region"),point=G(target,"/point"),frame=knot,positionErrorPx=V("positionError"),
                velocityErrorPxPerSecond=V("velocityError"),evidence=G(V("actuator"),"/evidence"),
                normalizedError=A("max",A("div",V("positionError"),G(V("actuator"),"/positionTolerance")),
                    A("div",V("velocityError"),G(V("actuator"),"/velocityTolerance"))),
                passed=Both(Q("le",V("positionError"),G(V("actuator"),"/positionTolerance")),
                    Q("le",V("velocityError"),G(V("actuator"),"/velocityTolerance"))))),"target"))
    ],R(checks=V("checks"),passed=_all(V("checks"),G(V("item"),"/passed")),
        score=Fold(V("checks"),C(0.0),A("max",V("acc"),G(V("item"),"/normalizedError"))))))
    define("verify-physical-correction",["artwork","targets","solved","loads"],L([
        ("measurement",call("physical-target-measurements",V("artwork"),V("targets"),V("solved"))),
    ],Require(Both(G(V("solved"),"/converged"),G(V("measurement"),"/passed")),
        Merge(V("solved"),R(kinematicControls=V("targets"),
            physicalCorrection=R(loads=V("loads"),targetChecks=G(V("measurement"),"/checks"),discreteCoupledMechanicsVerified=C(True),
                continuousLoadTransferProved=C(False)))),
        "actual-post-solve-planar-actuation-must-attain-targets-and-close-mechanical-obligations")))

    steps = Map(Range(C(1), Len(G(V("sampled"), "/times"))), L([
        ("start", At(G(V("sampled"), "/times"), Z("sub", V("step"), C(1)))), ("end", At(G(V("sampled"), "/times"), V("step")))],
        R(time=_rational(V("start"), floating=True), dt=_rational(V("end"), offset=_rational(V("start"), scale=C(-1)), floating=True),
            damping=G(V("dynamics"), "/damping"),
            forces=active_load(V("loads"),V("step"),V("extent")),
            forceExpressions=V("forces"), potentialExpression=C(None),
            inverseMass=R(diagonal=G(V("dynamics"), "/inverseMass")), massMatrix=C(None), coordinateUnits=G(V("receiver"), "/qBinding/coordinateUnits"),
            stateScale=G(V("dynamics"), "/stateScale"), forceScale=G(V("dynamics"), "/forceScale"), constraints=V("constraints"),
            controlReceipts=G(V("sampled"), "/calls"), trajectory=R(interpolation=C("cubic-hermite")), collisionGeometry=C(None),
            clock=R(start=V("start"), end=V("end"), units=C("s")))), "step")
    fixed = _flat(Map(G(V("artwork"), "/regions"), _flat(Map(G(V("region"), "/anchors"), _flat(Map(C([0, 1]), L([
        ("index", Z("add", Z("mul", Z("add", G(V("region"), "/pointOffset"), V("point")), C(2)), V("axis")))],
        List(R(index=V("index"), value=At(V("rest"), V("index"))), R(index=Z("add", V("extent"), V("index")), value=C(0.0)))), "axis")), "point")), "region"))
    initial = R(coordinates=V("rest"), velocity=G(V("dynamics"), "/initialVelocity"), multipliers=C([]))
    states = Concat(List(G(V("cycle"), "/initial")), Map(G(V("cycle"), "/frames"), G(V("item"), "/state")))
    define("dynamic-plan", ["artwork", "sampled", "receiver"],
        call("dynamic-plan-with-loads",V("artwork"),V("sampled"),V("receiver"),C(None)))
    define("dynamic-plan-with-loads", ["artwork", "sampled", "receiver", "loads"], L([
        ("dynamics", Require(Q("ne", G(V("artwork"), "/dynamics", C(None)), C(None)), G(V("artwork"), "/dynamics"),
            "actual-planar-metric-and-material-evidence-for-state-dependent-forces")),
        ("points", call("rest", V("artwork"))), ("rest", _flat(V("points"))), ("extent", Len(V("rest"))),
        ("extentCheck", Require(Both(Q("eq", Len(G(V("dynamics"), "/initialVelocity")), V("extent")),
            Q("eq", Len(G(V("dynamics"), "/inverseMass")), V("extent")), Q("eq", Len(G(V("dynamics"), "/forceScale")), V("extent")),
            Q("eq", Len(G(V("dynamics"), "/stateScale")), Z("mul", V("extent"), C(2))), Q("gt", Len(G(V("dynamics"), "/evidence")), C(0)),
            Q("ge", G(V("dynamics"), "/damping"), C(0.0)),
            _all(Concat(G(V("dynamics"), "/inverseMass"), G(V("dynamics"), "/forceScale"), G(V("dynamics"), "/stateScale")),
                Q("gt", V("item"), C(0.0))),
            _all(Filter(fixed, Q("ge", G(V("item"), "/index"), V("extent"))),
                Q("eq", At(G(V("dynamics"), "/initialVelocity"), Z("sub", G(V("item"), "/index"), V("extent"))), C(0.0)))),
            C(True), "actual-planar-generalized-mechanical-state-extent")),
        ("checked", checked), ("forceRows", force_rows), ("forces", forces), ("displacements", displacement_rows),
        ("externalForceWindow",T(G(V("sampled"),"/externalForcePlacement",C(False)),
            G(native_invocation(namespace,observe_force_window,Call("artwork.placeForce.window-input",V("sampled"),V("forces"))),
                "/result/observation") if observe_force_window else C(None),C(None))),
        ("constraints", Concat(Map(call("constraints", V("artwork"), C([])), static_constraint, "row"),
            _flat(Map(V("checked"), G(V("item"), "/constraints"))), Map(G(V("dynamics"), "/elasticEdges"), edge, "edge"), displaced)),
    ],R(cycleInput=R(initial=initial,stateScale=G(V("dynamics"),"/stateScale"),fixed=fixed,steps=steps),
        constraints=V("constraints"),loads=V("loads"),externalForceWindow=V("externalForceWindow"))))
    define("dynamic-solve", ["artwork", "sampled", "receiver"], L([
        ("prepared",call("dynamic-plan",V("artwork"),V("sampled"),V("receiver"))),
        ("cycle",G(native_invocation(namespace,operation,G(V("prepared"),"/cycleInput")),"/result"))],
        call("dynamic-realize",V("artwork"),V("sampled"),G(V("prepared"),"/constraints"),V("cycle"),
            G(V("prepared"),"/loads"),G(V("prepared"),"/externalForceWindow",C(None)),
            G(V("prepared"),"/cycleInput/steps/0/forceExpressions"))))
    soft_placement=G(V("sampled"),"/softTrajectoryPlacement",C(False))
    external_placement=G(V("sampled"),"/externalForcePlacement",C(False))
    mixed_placement=Both(external_placement,soft_placement)
    placed_physical=Either(external_placement,soft_placement)
    define("dynamic-realize",["artwork","sampled","constraints","cycle","loads","forceWindow","sourceLaws"],L([("states",states),
        ("covered",Both(G(V("cycle"),"/converged"),Q("eq",Len(V("states")),Len(G(V("sampled"),"/times"))))),
        ("originalGeometry", T(V("covered"),call("continuous-contacts",V("artwork"),V("states"),G(V("sampled"),"/times")),C(None))
            if verify_source_topology else C(None)),
        ("placedForceObservation",T(Both(G(V("cycle"),"/converged"),Either(
            external_placement,soft_placement)),
            Call("artwork.placeForce.verify-cycle",V("sampled"),V("cycle"),Z("mul",G(V("artwork"),"/pointCount"),C(2)),
                G(V("artwork"),"/dynamics/forceScale"),V("loads")),C(None)))],
        Merge(R(frames=Map(V("states"), Merge(V("state"), R(constraints=V("constraints"),points=Map(Range(C(0), G(V("artwork"), "/pointCount")),
            Map(C([0, 1]), At(G(V("state"), "/coordinates"), Z("add", Z("mul", V("point"), C(2)), V("axis"))), "axis"), "point"),
            converged=G(V("cycle"), "/converged"))), "state"),
            converged=Both(V("covered"),G(V("originalGeometry"),"/passed",C(False)) if verify_source_topology else C(True)),
            independentOriginalPlanarGeometry=V("originalGeometry"),
            nativeMechanicalCycle=V("cycle"),observationFrames=G(V("cycle"),"/frames"), sourceClock=G(V("sampled"), "/times"), continuousContacts=G(V("cycle"), "/continuousVerification"),
            externalForcePlacementObservation=T(Either(soft_placement,Q("eq",V("placedForceObservation"),C(None))),C(None),
                Merge(V("placedForceObservation"),R(continuousSourceWindow=V("forceWindow")))),
            trajectory=C("actual-native-generalized-planar-cubic-hermite"), physicalModelValidity=C("requires-independent-material-and-force-evidence"),
            endpointIsObservation=C(True), empiricalAcceptance=C("required")),
            T(mixed_placement,R(mixedPhysicalPlacementObservation=T(Q("eq",V("placedForceObservation"),C(None)),C(None),
                Merge(V("placedForceObservation"),R(continuousExternalContributionWindow=V("forceWindow"))))),
                T(soft_placement,R(softTrajectoryPlacementObservation=V("placedForceObservation")),R())),
            T(placed_physical,R(physicalSourceLaws=V("sourceLaws")),R()))))
    # Do this only for the selected converged result. Inverse trial candidates
    # retain the actual source-law vector but do not pay for interval evidence.
    define("attach-feedback-envelope",["sampled","solved"],
        T(Both(placed_physical,G(V("solved"),"/converged")),Merge(V("solved"),
            R(continuousPhysicalSourceLawEnvelope=G(native_invocation(namespace,observe_feedback_curve,
                Call("artwork.placeForce.feedback-curve-input",V("sampled"),G(V("solved"),"/physicalSourceLaws"),
                    G(V("solved"),"/nativeMechanicalCycle"))),"/result/observation"))),V("solved"))
        if observe_feedback_curve else V("solved"))
    motion=V("motion")
    sampled=G(motion,"/sampled",C(None))
    solved=G(motion,"/solved",C(None))
    frames=G(solved,"/frames",C([]))
    seam=G(solved,"/continuousPhysicalSourceLawEnvelope/sourceLawSeam",C(None))
    # This is an extra source-law gate. Observed raster equality, protection,
    # separate loop proof and previous release checks remain in the caller.
    define("placed-physical-seam",["motion"],T(Either(G(sampled,"/externalForcePlacement",C(False)),
        G(sampled,"/softTrajectoryPlacement",C(False))),Both(Q("gt",Len(frames),C(1)),
            Q("eq",G(seam,"/state",C(None)),C("proved")),G(seam,"/oneSidedValueAndFirstDerivativeEqual",C(False)),
            Q("eq",G(solved,"/physicalCorrection/loads",C(None)),C(None)),
            Q("eq",G(At(frames,C(0)),"/coordinates"),G(At(frames,Z("sub",Len(frames),C(1))),"/coordinates")),
            Q("eq",G(At(frames,C(0)),"/velocity"),G(At(frames,Z("sub",Len(frames),C(1))),"/velocity"))),C(True)))
    return result
