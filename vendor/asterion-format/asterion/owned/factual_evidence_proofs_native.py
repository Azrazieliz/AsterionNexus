"""Verify exact signed evidence scope before comparing factual assertions."""
from .construction_native import and_, kind_is
from .identification_native import filter_
from .narrative_native import rational
from .production_native import integer, length, scoped_request
from .resolver_native import at, bind, branch, compare, const, function, get, map_, record, require, var


def factual_proof_functions(policy):
    source,span=var("source"),var("span")
    start=get(source,"/literalWindow/startScalar")
    anchor=record(sha256=get(source,"/sourceSha256"),startScalar=integer("add",start,get(span,"/start")),
        endScalar=integer("add",start,get(span,"/end")),literal=get(span,"/text"))
    handle=var("handle")
    read={"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
        id=get(handle,"/object"),pointer=const(""),limit=const(1))}
    pinned=var("proof")
    literal=get(pinned,"/anchor/literal")
    authority=get(handle,"/namespace")
    spec=var("spec")
    interval=get(spec,"/interval")
    kind=get(pinned,"/kind")
    types={"identity":"linguistics:pinned-identity-correspondence","time":"linguistics:pinned-time-interval",
        "lineage":"linguistics:pinned-source-lineage","value":"linguistics:pinned-proposition-value"}
    value=get(spec,"/value")
    value_type=get(spec,"/valueType")
    typed_value=branch(compare("eq",value_type,const("number")),kind_is(value,"number"),
        branch(compare("eq",value_type,const("string")),kind_is(value,"string"),
            branch(compare("eq",value_type,const("boolean")),kind_is(value,"boolean"),
                and_(compare("eq",value_type,const("null")),kind_is(value,"null")))))
    def label(term):
        return and_(kind_is(term,"string"),compare("gt",length(term),const(0)),compare("le",length(term),const(512)))
    def signed(kind_name):
        return compare("in",authority,const(policy.get("proofAuthorities",{}).get(kind_name,[])))
    simple_time=and_(label(get(interval,"/timeline")),compare("in",get(interval,"/clock"),const(["gregorian-day","story-rational"])),
        compare("lt",rational(get(interval,"/start")),rational(get(interval,"/end"))))
    body=bind([
        ("handle_scope",require(compare("in",authority,const(sorted(set().union(*policy.get("proofAuthorities",{}).values())))),
            const(True),"actual-authorized-factual-proof-provider")),
        ("response",read),
        ("records",require(and_(get(var("response"),"/complete"),compare("eq",length(get(var("response"),"/records")),const(1))),
            get(var("response"),"/records"),"one-exact-pinned-factual-proof-record")),
        ("actual",at(var("records"),const(0))),
        ("object_identity",require(compare("eq",get(var("actual"),"/id"),get(handle,"/object")),const(True),"exact-factual-proof-source-object")),
        ("proof",get(var("actual"),"/payload")),
        ("spec",get(pinned,"/evidence")),
        ("proof_kind",require(compare("in",kind,const(list(types))),const(True),"known-typed-factual-proof-scope")),
        ("authority",require(and_(compare("eq",get(var("actual"),"/type"),at(const(types),kind)),
            branch(compare("eq",kind,const("identity")),signed("identity"),
                branch(compare("eq",kind,const("time")),signed("time"),
                    branch(compare("eq",kind,const("lineage")),signed("lineage"),signed("value"))))),const(True),
            "factual-proof-authority-and-semantic-record-type")),
        ("anchor",require(and_(compare("eq",length(get(pinned,"/anchor/sha256")),const(64)),
            branch(compare("eq",kind,const("lineage")),const(True),and_(kind_is(literal,"string"),compare("gt",length(literal),const(0)),
                kind_is(get(pinned,"/anchor/startScalar"),"integer"),kind_is(get(pinned,"/anchor/endScalar"),"integer"),
                compare("ge",get(pinned,"/anchor/startScalar"),const(0)),
                compare("eq",length(literal),integer("sub",get(pinned,"/anchor/endScalar"),get(pinned,"/anchor/startScalar")))))),
            const(True),"factual-proof-exact-source-byte-identity-and-literal-scalar-anchor")),
        ("typed",require(branch(compare("eq",kind,const("identity")),and_(label(get(spec,"/identityNamespace")),label(get(spec,"/entity"))),
            branch(compare("eq",kind,const("time")),simple_time,
                branch(compare("eq",kind,const("lineage")),and_(label(get(spec,"/lineage")),label(get(spec,"/work"))),
                    and_(label(get(spec,"/property")),label(get(spec,"/unit")),typed_value)))),
            const(True),"actual-typed-factual-identity-time-lineage-or-value-evidence")),
    ],record(kind=kind,anchor=get(pinned,"/anchor"),evidence=spec,
        receipt=record(namespace=authority,revision=get(handle,"/revision"),object=get(handle,"/object"))))
    proof_item=var("item")
    normalized=var("normalized")
    chosen=bind([
        ("matches",filter_(var("proofs"),"item",and_(compare("eq",get(proof_item,"/kind"),var("kind")),
            compare("eq",get(proof_item,"/anchor"),var("anchor"))))),
        ("normalized",{"op":"unique","value":map_(var("matches"),"item",get(proof_item,"/evidence"))}),
    ],record(
        status=branch(compare("eq",length(normalized),const(1)),const("pinned"),
            branch(compare("eq",length(normalized),const(0)),const("unavailable"),const("conflicting-pins"))),
        evidence=branch(compare("eq",length(normalized),const(1)),at(normalized,const(0)),const(None)),
        receipts=map_(var("matches"),"item",get(proof_item,"/receipt"))))
    left,right=var("left"),var("right")
    a=get(left,"/evidence/interval");z=get(right,"/evidence/interval")
    both_intervals=and_(compare("eq",get(left,"/status",None),const("pinned")),compare("eq",get(right,"/status",None),const("pinned")))
    intersection=branch(both_intervals,branch(and_(
        compare("eq",get(a,"/timeline"),get(z,"/timeline")), compare("eq",get(a,"/clock"),get(z,"/clock"))),
        branch(and_(compare("lt",rational(get(a,"/start")),rational(get(z,"/end"))),
            compare("lt",rational(get(z,"/start")),rational(get(a,"/end")))),const("pinned-overlap"),const("pinned-disjoint")),
        const("different-clock-or-timeline")),const("temporal-evidence-unresolved"))
    return {"factual.span-anchor":function(["source","span"],anchor),
        "factual.read-proof":function(["handle"],body),
        "factual.matched-proof":function(["proofs","kind","anchor"],chosen),
        "factual.temporal-comparison":function(["left","right"],intersection)}
