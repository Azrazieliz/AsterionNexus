"""Grounded conditional inference over typed, exact source assertions."""
from .construction_native import and_, fold
from .identification_native import filter_
from .narrative_native import negate, rational
from .production_native import length
from .resolver_native import array, bind, branch, call, compare, concat, const, function, get, map_, record, require, var


def factual_inference_functions(policy):
    a,b=var("first"),var("second")
    rule=var("rule")
    bound_identity=const("pinned-correspondence")
    allowed=and_(
        get(a,"/eligible"),get(b,"/eligible"),
        compare("eq",get(a,"/predicate/property"),get(rule,"/leftProperty")),
        compare("eq",get(b,"/predicate/property"),get(rule,"/rightProperty")),
        compare("eq",get(a,"/assertion/polarity"),const("positive")),
        compare("eq",get(b,"/assertion/polarity"),const("positive")),
        compare("eq",get(a,"/subject/kind"),bound_identity),compare("eq",get(b,"/object/kind"),bound_identity),
        compare("eq",get(a,"/object/kind"),bound_identity),compare("eq",get(a,"/object"),get(b,"/subject")),
        compare("ne",get(a,"/anchor"),get(b,"/anchor")),
        negate(compare("in",get(a,"/anchor"),var("contested"))),negate(compare("in",get(b,"/anchor"),var("contested"))),
        branch(get(rule,"/distinctEndpoints",True),compare("ne",get(a,"/subject"),get(b,"/object")),const(True)),
        compare("eq",call("factual.temporal-comparison",get(a,"/timeEvidence",None),get(b,"/timeEvidence",None)),const("pinned-overlap")))
    left=get(a,"/timeEvidence/evidence/interval")
    right=get(b,"/timeEvidence/evidence/interval")
    def endpoint(point,op):
        x,y=rational(get(left,"/"+point)),rational(get(right,"/"+point))
        return branch(compare(op,x,y),x,y)
    derived=record(
        rule=get(rule,"/id"),subject=get(a,"/subject"),property=get(rule,"/conclusionProperty"),object=get(b,"/object"),
        interval=record(timeline=get(left,"/timeline"),clock=get(left,"/clock"),start=endpoint("start","ge"),end=endpoint("end","le")),
        premises=array(a,b),status=const("conditional-inference-from-attributed-sources"),
        externalTruthAsserted=const(False),canonicalWrite=const(False))
    rules=const(policy.get("inferenceRules",[]))
    checked=filter_(var("comparisons"),"comparison",compare("in",get(var("comparison"),"/kind"),
        const(["potential-source-contradiction","contradictory-source-assertions"])))
    contested={"op":"unique","value":fold(checked,"comparison",const([]),concat(var("acc"),
        array(get(var("comparison"),"/left/anchor"),get(var("comparison"),"/right/anchor"))))}
    return {"factual.derive-grounded":function(["claims","comparisons"],bind([
        ("contested",contested),
    ],fold(rules,"rule",const([]),fold(var("claims"),"first",var("acc"),
        fold(var("claims"),"second",var("acc"),branch(allowed,
            require(compare("lt",length(var("acc")),const(policy.get("maximumConclusions",0))),
                concat(var("acc"),array(derived)),"complete-bounded-factual-rule-groundings"),var("acc")))))))}
