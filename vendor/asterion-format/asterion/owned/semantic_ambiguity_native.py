"""Compare supported duplex readings by meaning, not decoder token order."""
from .construction_native import fold
from .identification_native import all_, filter_, keys
from .narrative_native import both, negate, rational, without
from .production_native import length
from .resolver_native import array, bind, branch, call, compare, concat, const, function, get, map_, merge, record, var


def ambiguity_functions():
    text, reading, clause = var("text"), var("reading"), var("clause")
    claim, mention=var("claim"),var("mention")
    span=get(mention,"/span")
    choices={"op":"sort","value":get(mention,"/alternatives")}
    authorized=filter_(var("permissions"),"permission",both(call("semantic.span",text,var("permission")),
        compare("eq",get(var("permission"),"/start"),get(span,"/start")),
        compare("eq",get(var("permission"),"/end"),get(span,"/end")),
        compare("eq",{"op":"sort","value":get(var("permission"),"/entities")},choices)))
    normalized_claim=merge(branch(compare("in",get(claim,"/kind"),const(["source-assertion","conditional-source"])),claim,without(claim,const(["reference"]))),
        branch(compare("in",const("participants"),keys(claim)),record(participants={"op":"sort","value":get(claim,"/participants")}),const({})),
        branch(compare("in",const("time"),keys(claim)),record(time=rational(get(claim,"/time"))),const({})))
    literal_meanings=fold(get(reading,"/clauses"),"clause",const([]),concat(var("acc"),
        map_(get(clause,"/claims"),"claim",record(span=get(clause,"/span"),
            meaning=record(kind=const("commitment"),content=normalized_claim,commitment=get(clause,"/commitment"),speaker=get(clause,"/speaker")))),
        map_(get(clause,"/mentions"),"mention",record(span=span,meaning=record(kind=const("referent"),
            origin=array(get(span,"/start"),get(span,"/end")),
            choice=branch(compare("gt",length(authorized),const(0)),record(permittedAlternatives=choices),
                record(selected=get(mention,"/selected"))))))))
    eligible=filter_(var("readings"),"row",both(get(var("row"),"/supportedInterpretation"),get(var("row"),"/check/compatible")))
    projected=map_(var("eligible"),"row",bind([
        ("rows",call("semantic.meaning-items",text,get(var("row"),"/reading"),var("permissions"))),
        ("meaning",{"op":"unique","value":{"op":"sort","value":map_(var("rows"),"entry",get(var("entry"),"/meaning"))}}),
    ],record(items=var("rows"),meaning=var("meaning"))))
    signatures={"op":"unique","value":map_(var("projected"),"row",get(var("row"),"/meaning"))}
    item=var("item")
    differs=negate(all_(var("projected"),"alternative",compare("in",get(item,"/meaning"),get(var("alternative"),"/meaning"))))
    disputed=fold(var("projected"),"alternative_row",const([]),concat(var("acc"),
        map_(filter_(get(var("alternative_row"),"/items"),"item",differs),"item",
            record(code=const("materially-ambiguous-native-interpretation"),span=get(item,"/span"),alternative=get(item,"/meaning")))))
    return {
        "semantic.meaning-items":function(["text","reading","permissions"],literal_meanings),
        "semantic.material-ambiguity":function(["text","readings","permissions"],bind([
            ("eligible",eligible),
            ("projected",projected),
            ("signatures",signatures),
        ],record(
            distinctMeanings=length(var("signatures")),
            counterexamples=branch(compare("gt",length(var("signatures")),const(1)),
                {"op":"unique","value":disputed},const([])),
            sourceOrderedInterpretationRetained=const(True)))),
    }
