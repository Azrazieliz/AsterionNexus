"""Lower enrolled spatial actions into operative native material constraints.

Only actions explicitly opting into this solver authority affect motion.
Geometry/visibility and the original action window remain separately
observed. Distance, facing and material-point locks preserve their separate
meaning; a kinematic point lock is not a contact, friction or grip law.
"""
from .construction_native import and_, fold
from .production_native import arithmetic, integer, length
from .resolver_native import (array, at, bind, branch, call, compare, concat, const, filter_, function, get, map_,
                              merge, record, require, var)


def constraint_functions():
    definitions={}
    define=lambda name,args,body:definitions.update({"spatial.action."+name:function(args,body)})
    scalar=lambda value:record(op=const("constant"), value=value)
    expr=lambda op,*args:record(op=const(op),args=array(*args))
    rational=lambda value,scale=1:{"op":"rational","value":value,
        "scale":const({"numerator":scale,"denominator":1})}
    difference=lambda a,z:get({"op":"rational","value":a,"offset":rational(z,-1)},"/numerator")
    bound=var("anchor")
    denominator=get(bound,"/denominator")
    weights=get(bound,"/weights")
    define("anchor",["anchor"],bind([
        ("denominator",require(compare("in",denominator,const([1<<i for i in range(32)])),denominator,
            "actual-dyadic-spatial-solver-anchor")),
        ("weights",require(and_(compare("eq",length(weights),const(3)),
            *[compare("ge",at(weights,const(i)),const(0)) for i in range(3)],
            compare("eq",integer("add",integer("add",at(weights,const(0)),at(weights,const(1))),at(weights,const(2))),var("denominator"))),
            weights,"actual-exact-nonnegative-native-anchor-weights")),
    # Every admitted integer is bounded by the power-of-two denominator
    # (at most 2**31), so this division is exact in binary64, including zero
    # and unit weights. Canonical rational decoding would reject legitimate
    # shared-denominator weights such as 2/4 or 0/4 as unreduced.
    ],record(component=get(bound,"/component"),triangle=get(bound,"/triangle"),
        barycentric=map_(var("weights"),"weight",arithmetic("div",var("weight"),var("denominator"))))))
    a=var("action")
    limits=get(a,"/solverConstraint")
    event_kind=get(a,"/kind")
    near=get(a,"/distance/nearMetres")
    far=get(a,"/distance/farMetres")
    margin=get(limits,"/marginMetres")
    upper=compare("in",event_kind,const(["hold","approach"]))
    ramp=compare("in",event_kind,const(["approach","separate"]))
    derive_limit=branch(upper,arithmetic("sub",near,margin),arithmetic("add",far,margin))
    clock=lambda value:{"op":"rational","value":value,"float":True}
    physical_window={"op":"rational","value":get(a,"/window/end"),
        "offset":rational(get(a,"/window/start"),-1),"float":True}
    threshold=branch(upper,near,far)
    square=lambda scalar:arithmetic("mul",scalar,scalar)
    loose=get(limits,"/looseMetres",None)
    seconds=record(op=const("time"))
    # Ramp in physical distance rather than squared distance. The independently
    # rebound observer still requires native monotonicity and strict endpoints.
    limit_expr=branch(ramp,bind([
        ("loose",require(branch(upper,compare("gt",loose,far),
            and_(compare("gt",loose,const(0.)),compare("lt",loose,near))),
            loose,"actual-relaxed-start-envelope-for-moving-action")),
        ("start",clock(get(a,"/window/start"))),
        ("span",require(and_(compare("gt",difference(get(a,"/window/end"),get(a,"/window/start")),const(0)),
            compare("gt",clock(get(a,"/window/end")),var("start")),compare("gt",physical_window,const(0.))),
            physical_window,
            "positive-exact-action-envelope-window")),
    ],expr("add",scalar(var("loose")),expr("mul",scalar(arithmetic("sub",var("limit_value"),var("loose"))),
        expr("div",expr("sub",seconds,scalar(var("start"))),scalar(var("span")))))),scalar(var("limit_value")))
    define("one",["geometry","programId","action"],bind([
        ("safe",require(and_(compare("in",event_kind,const(["hold","clear","approach","separate"])),
            compare("eq",get(limits,"/schema"),const("asterion.spatial-distance-solver-authority/1")),
            compare("gt",near,const(0.)),compare("gt",far,near),
            compare("gt",margin,const(0.)),branch(upper,compare("lt",margin,near),const(True)),
            compare("gt",get(limits,"/residualScale"),const(0.))),
            const(True),"explicit-spatial-action-solver-authority-and-positive-physical-margin")),
        ("actor",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/actor")))),
        ("target",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/target")))),
        ("distinct",require(compare("ne",get(var("actor"),"/selected"),get(var("target"),"/selected")),const(True),
            "actual-distinct-spatial-action-material-faces")),
        ("difference",call("contact.diff",get(var("actor"),"/point"),get(var("target"),"/point"))),
        ("distance2",call("contact.dot",var("difference"),var("difference"))),
        ("derived",derive_limit),
        ("limit_value",require(branch(upper,
            and_(compare("gt",var("derived"),const(0.)),compare("lt",var("derived"),near)),
            compare("gt",var("derived"),far)),var("derived"),"actual-positive-separation-from-observed-action-threshold")),
        # Keep a strict physical margin even after the numerical interval
        # observer's roundoff allowance. The event proof stays independent.
        ("slack",arithmetic("mul",const(0.125),arithmetic("abs",
            arithmetic("sub",square(threshold),square(var("limit_value")))))),
        ("allowance",require(compare("gt",var("slack"),const(0.)),var("slack"),
            "positive-contained-continuous-action-roundoff-margin")),
        ("limit",limit_expr),
        ("limit2",expr("mul",var("limit"),var("limit"))),
    ],record(id=concat(const("spatial-action/"),{"op":"digest","domain":"native-E04-authored-action-constraint/v1",
        "value":record(program=var("programId"),action=get(a,"/id"))}),kind=const("nonnegative"),compliance=const(0.),
        unit=const("m^2"),residualScale=get(limits,"/residualScale"),continuousTolerance=var("allowance"),friction=const(None),
        expression=branch(upper,expr("sub",var("limit2"),var("distance2")),
            expr("sub",var("distance2"),var("limit2"))))))
    facing=get(a,"/facing")
    authority=get(facing,"/solverAuthority")
    minimum=get(facing,"/minimumCosine")
    margin=get(authority,"/marginCosine")
    normal=var("corners")
    define("normal",["corners"],call("contact.cross",
        call("contact.diff",at(normal,const(1)),at(normal,const(0))),
        call("contact.diff",at(normal,const(2)),at(normal,const(0)))))
    define("facing",["geometry","programId","action"],bind([
        ("limit",arithmetic("add",minimum,margin)),
        ("scope",require(and_(compare("eq",get(facing,"/schema"),const("asterion.native-spatial-facing/1")),
            compare("in",get(facing,"/mode"),const(["aligned","opposed"])),
            compare("eq",get(authority,"/schema"),const("asterion.native-spatial-facing-solver-authority/1")),
            compare("gt",minimum,const(0.)),compare("gt",var("limit"),minimum),compare("lt",var("limit"),const(1.)),
            compare("gt",margin,const(0.)),compare("gt",get(authority,"/residualScale"),const(0.))),
            const(True),"explicit-spatial-facing-authority-and-positive-dimensionless-margin")),
        ("actor",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/actor")))),
        ("target",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/target")))),
        ("distinct",require(compare("ne",get(var("actor"),"/selected"),get(var("target"),"/selected")),const(True),
            "actual-spatial-facing-must-bind-distinct-oriented-faces")),
        ("normal1",call("spatial.action.normal",get(var("actor"),"/corners"))),
        ("normal2",call("spatial.action.normal",get(var("target"),"/corners"))),
        ("norm",expr("sqrt",expr("mul",call("contact.dot",var("normal1"),var("normal1")),
            call("contact.dot",var("normal2"),var("normal2"))))),
        ("dot",call("contact.dot",var("normal1"),var("normal2"))),
        ("signed",branch(compare("eq",get(facing,"/mode"),const("opposed")),expr("neg",var("dot")),var("dot"))),
    ],record(id=concat(const("spatial-facing/"),{"op":"digest","domain":"native-E04-authored-facing-constraint/v1",
        "value":record(program=var("programId"),action=get(a,"/id"))}),kind=const("nonnegative"),compliance=const(0.),
        unit=const("1"),residualScale=get(authority,"/residualScale"),continuousTolerance=arithmetic("mul",const(0.125),margin),
        friction=const(None),expression=expr("sub",expr("div",var("signed"),var("norm")),scalar(var("limit"))))))
    lock=get(a,"/materialLock")
    authority=get(lock,"/solverAuthority")
    maximum=get(lock,"/maximumErrorMetres")
    margin=get(authority,"/marginMetres")
    define("material-lock",["geometry","programId","action"],bind([
        ("limit",arithmetic("sub",maximum,margin)),
        ("scope",require(and_(compare("eq",get(a,"/kind"),const("hold")),
            compare("eq",get(lock,"/schema"),const("asterion.native-relative-material-lock/1")),
            compare("eq",get(lock,"/offsetFrame"),const("world")),compare("eq",length(get(lock,"/offsetMetres")),const(3)),
            compare("eq",get(authority,"/schema"),const("asterion.native-relative-material-lock-solver/1")),
            compare("gt",maximum,const(0.)),compare("gt",margin,const(0.)),
            compare("gt",var("limit"),const(0.)),compare("lt",var("limit"),maximum),
            compare("gt",get(authority,"/residualScale"),const(0.))),const(True),
            "exact-hold-window-and-explicit-material-point-lock-authority")),
        ("actor",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/actor")))),
        ("target",call("contact.anchor",var("geometry"),call("spatial.action.anchor",get(a,"/target")))),
        ("distinct",require(compare("ne",get(var("actor"),"/selected"),get(var("target"),"/selected")),const(True),
            "actual-distinct-material-points-on-original-posed-faces")),
        ("relative",call("contact.diff",get(var("actor"),"/point"),get(var("target"),"/point"))),
        ("error",call("contact.diff",var("relative"),map_(get(lock,"/offsetMetres"),"offset",scalar(var("offset"))))),
        ("error2",call("contact.dot",var("error"),var("error"))),
        ("slack",arithmetic("mul",const(0.125),arithmetic("sub",square(maximum),square(var("limit"))))),
        ("allowance",require(compare("gt",var("slack"),const(0.)),var("slack"),
            "representable-contained-material-point-lock-observation-margin")),
    ],record(id=concat(const("spatial-material-lock/"),{"op":"digest","domain":"native-E04-material-point-lock/v1",
        "value":record(program=var("programId"),action=get(a,"/id"))}),kind=const("nonnegative"),compliance=const(0.),
        unit=const("m^2"),residualScale=get(authority,"/residualScale"),continuousTolerance=var("allowance"),friction=const(None),
        expression=expr("sub",scalar(square(var("limit"))),var("error2")))))
    define("equations",["geometry","programId","action"],concat(
        branch(compare("ne",get(a,"/solverConstraint",None),const(None)),
            array(call("spatial.action.one",var("geometry"),var("programId"),a)),const([])),
        branch(compare("ne",get(a,"/facing/solverAuthority",None),const(None)),
            array(call("spatial.action.facing",var("geometry"),var("programId"),a)),const([])),
        branch(compare("ne",get(a,"/materialLock/solverAuthority",None),const(None)),
            array(call("spatial.action.material-lock",var("geometry"),var("programId"),a)),const([]))))
    native=var("program")
    action=var("scoped")
    active=filter_(get(native,"/actions"),"scoped",and_(
        compare("ge",difference(var("left"),get(action,"/window/start")),const(0)),
        compare("ge",difference(get(action,"/window/end"),var("right")),const(0))))
    define("step-constraints",["geometry","programs","left","right"],fold(var("programs"),"program",const([]),
        concat(var("acc"),fold(active,"scoped",const([]),
            concat(var("acc"),call("spatial.action.equations",var("geometry"),get(native,"/id"),action))))))
    define("bind-plan",["motion","requirements"],branch(compare("eq",var("requirements"),const(None)),
        branch(compare("eq",get(var("motion"),"/spatialActionPrograms",None),const(None)),var("motion"),
            merge(var("motion"),record(spatialActionPrograms=const([])))),
        merge(var("motion"),record(spatialActionPrograms=filter_(var("requirements"),"program",
            compare("eq",get(native,"/schema"),const("asterion.spatial-anchor-action-program/1")))))))
    return definitions
