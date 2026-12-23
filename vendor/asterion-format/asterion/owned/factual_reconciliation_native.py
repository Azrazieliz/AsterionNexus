"""Reconcile attributed source candidates without asserting canonical truth."""
from __future__ import annotations

from .construction_native import and_, fold
from .contracts import OwnedFault
from .factual_evidence_proofs_native import factual_proof_functions
from .factual_inference_native import factual_inference_functions
from .identification_native import filter_, keys
from .narrative_native import any_, rational
from .production_native import length, native_invocation
from .resolver_native import array, at, bind, branch, call, compare, concat, const, function, get, map_, record, require, var


def reconciliation_policy(value, observer):
    fields={"maximumSources","maximumClaims","maximumBindings","relationSemantics"}
    if (not isinstance(value,dict) or not fields<=set(value)<=fields|{"proofAuthorities","inferenceRules","maximumConclusions"} or
            any(type(value[f]) is not int or value[f]<=0 for f in fields-{"relationSemantics"})
            or not isinstance(value["relationSemantics"],dict) or not value["relationSemantics"]
            or set(value["relationSemantics"])-set(observer["locales"])):
        raise OwnedFault("invalid_profile","Native factual reconciliation needs explicit bounded grammatical predicate scopes")
    for locale,table in value["relationSemantics"].items():
        if not isinstance(table,dict) or not table:
            raise OwnedFault("invalid_profile","An admitted locale needs mappings with actual predicate semantics",locale=locale)
        for relation in table.values():
            if (not isinstance(relation,dict) or set(relation)!={"property","cardinality"}
                    or not isinstance(relation["property"],str) or not relation["property"]
                    or relation["cardinality"] not in ("single","multiple")):
                raise OwnedFault("invalid_profile","Invalid predicate semantics",locale=locale)
    cardinalities={}
    for table in value["relationSemantics"].values():
        for relation in table.values():
            if cardinalities.setdefault(relation["property"],relation["cardinality"])!=relation["cardinality"]:
                raise OwnedFault("invalid_profile","The same semantic property must have a consistent cardinality")
    authorities=value.get("proofAuthorities",{})
    if (not isinstance(authorities,dict) or set(authorities)-{"identity","time","lineage","value"}
            or any(not isinstance(names,list) or any(not isinstance(name,str) or not name for name in names) or len(set(names))!=len(names)
                   for names in authorities.values())):
        raise OwnedFault("invalid_profile","Each optional factual proof requires exact authorized signer namespaces")
    rules=value.get("inferenceRules",[])
    maximum=value.get("maximumConclusions",0)
    if (not isinstance(rules,list) or type(maximum) is not int or maximum<0
            or rules and (maximum==0 or not authorities.get("identity") or not authorities.get("time"))
            or not rules and maximum):
        raise OwnedFault("invalid_profile","Factual inference requires pinned identity/time and an explicit conclusion extent")
    rule_ids=set()
    for rule in rules:
        if (not isinstance(rule,dict) or not {"id","leftProperty","rightProperty","conclusionProperty"}<=set(rule)
                <= {"id","leftProperty","rightProperty","conclusionProperty","distinctEndpoints"}
                or not isinstance(rule["id"],str) or not rule["id"] or rule["id"] in rule_ids
                or any(not isinstance(rule[key],str) or rule[key] not in cardinalities
                       for key in ("leftProperty","rightProperty","conclusionProperty"))
                or type(rule.get("distinctEndpoints",True)) is not bool):
            raise OwnedFault("invalid_profile","Inference rules must name actual admitted typed semantic predicates")
        rule_ids.add(rule["id"])
    return value


def reconciliation_functions(policy):
    source=var("source")
    binding=var("binding")
    rel=var("relation")
    reading=var("reading")
    mention=var("mention")
    scope=record(sha256=get(source,"/sourceSha256"),startScalar=get(source,"/literalWindow/startScalar"),
        endScalar=get(source,"/literalWindow/endScalar"))
    literal_passages = record(locale=get(source,"/locale"),source=get(source,"/source"),original=scope)
    # Keep the actual spelling next to, not inside, the identity key. Two
    # mentions of the same pinned entity must still compare equal even if
    # their original text, spelling or scalar coordinates differ.
    mention_anchor=bind([
        ("rows",filter_(get(reading,"/mentions"),"mention",compare("eq",get(mention,"/id"),var("id")))),
        ("mention",at(require(compare("eq",length(var("rows")),const(1)),var("rows"),"exact-local-source-mention"),const(0))),
    ],call("factual.span-anchor",source,get(mention,"/span")))
    identity=bind([
        ("literal_key",call("factual.mention-anchor",source,reading,var("id"))),
        ("pinned",call("factual.matched-proof",var("proofs"),const("identity"),var("literal_key"))),
        ("bindings",filter_(var("bindings"),"binding",compare("eq",get(binding,"/mention"),var("literal_key")))),
        ("entity_ids",{"op":"unique","value":map_(var("bindings"),"binding",get(binding,"/entity"))}),
    ],branch(compare("eq",get(var("pinned"),"/status"),const("pinned")),
        record(kind=const("pinned-correspondence"),namespace=get(var("pinned"),"/evidence/identityNamespace"),id=get(var("pinned"),"/evidence/entity")),
        branch(compare("eq",get(var("pinned"),"/status"),const("conflicting-pins")),
            record(kind=const("ambiguous-correspondence"),anchor=var("literal_key")),
        branch(compare("eq",length(var("entity_ids")),const(1)),record(kind=const("proposed-correspondence"),id=at(var("entity_ids"),const(0))),
        record(kind=branch(compare("eq",length(var("entity_ids")),const(0)),const("local-source-mention"),const("ambiguous-correspondence")),
            anchor=var("literal_key"),alternatives=var("entity_ids"))))))
    semantics=const(policy["relationSemantics"])
    obj_literal=get(rel,"/object/literal",None)
    temporal=get(rel,"/temporalEvidence",None)
    relation=bind([
        ("vocabulary",branch(compare("in",get(source,"/locale"),keys(semantics)),at(semantics,get(source,"/locale")),const({}))),
        ("role",get(rel,"/predicate")),
        ("semantic",branch(compare("in",var("role"),keys(var("vocabulary"))),at(var("vocabulary"),var("role")),const(None))),
        ("time",branch(compare("eq",temporal,const(None)),const(None),call("factual.matched-proof",var("proofs"),const("time"),call("factual.span-anchor",source,temporal)))),
        ("lineage",call("factual.matched-proof",var("proofs"),const("lineage"),record(sha256=get(source,"/sourceSha256")))),
        ("pinned_value",branch(compare("eq",obj_literal,const(None)),const(None),
            call("factual.matched-proof",var("proofs"),const("value"),call("factual.span-anchor",source,obj_literal)))),
        ("subject",call("factual.mention-key",source,reading,get(rel,"/subject"),var("bindings"),var("proofs"))),
        ("object",branch(compare("eq",obj_literal,const(None)),
            call("factual.mention-key",source,reading,get(rel,"/object/mention"),var("bindings"),var("proofs")),
            branch(compare("eq",get(var("pinned_value"),"/status"),const("conflicting-pins")),record(kind=const("ambiguous-correspondence")),
                branch(and_(compare("eq",get(var("pinned_value"),"/status"),const("pinned")),compare("ne",var("semantic"),const(None)),
                    compare("eq",get(var("pinned_value"),"/evidence/property"),get(var("semantic"),"/property"))),
                    record(kind=const("pinned-typed-value"),value=branch(compare("eq",get(var("pinned_value"),"/evidence/valueType"),const("number")),
                        rational(get(var("pinned_value"),"/evidence/value")),get(var("pinned_value"),"/evidence/value")),
                        valueType=get(var("pinned_value"),"/evidence/valueType"),unit=get(var("pinned_value"),"/evidence/unit")),
                    record(kind=const("exact-literal"),value=get(obj_literal,"/text")))))),
    ],record(source=literal_passages,subject=var("subject"),object=var("object"),predicate=var("semantic"),assertion=rel,
        subjectMention=branch(compare("eq",get(var("subject"),"/kind"),const("pinned-correspondence")),
            call("factual.mention-anchor",source,reading,get(rel,"/subject")),const(None)),
        objectMention=branch(compare("eq",get(var("object"),"/kind"),const("pinned-correspondence")),
            call("factual.mention-anchor",source,reading,get(rel,"/object/mention")),const(None)),
        position=get(rel,"/evidence"),anchor=call("factual.span-anchor",source,get(rel,"/evidence")),origin=const("parser-observation-not-world-fact"),
        timeEvidence=var("time"),lineageEvidence=var("lineage"),valueEvidence=var("pinned_value"),
        eligible=and_(compare("ne",var("semantic"),const(None)),
            compare("eq",get(rel,"/commitment"),const("asserted")),
            compare("ne",get(var("subject"),"/kind"),const("ambiguous-correspondence")),
            compare("ne",get(var("object"),"/kind"),const("ambiguous-correspondence")))))
    left,right=var("left"),var("right")
    same_object=compare("eq",get(left,"/object"),get(right,"/object"))
    same_polarity=compare("eq",get(left,"/assertion/polarity"),get(right,"/assertion/polarity"))
    positive_pair=and_(compare("eq",get(left,"/assertion/polarity"),const("positive")),same_polarity)
    left_obj=get(left,"/object");right_obj=get(right,"/object")
    exact_identity=compare("eq",get(left,"/subject/kind"),const("pinned-correspondence"))
    exact_objects=any_(and_(compare("eq",get(left_obj,"/kind"),const("pinned-correspondence")),
        compare("eq",get(right_obj,"/kind"),const("pinned-correspondence"))),
        and_(compare("eq",get(left_obj,"/kind"),const("pinned-typed-value")),compare("eq",get(right_obj,"/kind"),const("pinned-typed-value")),
            compare("eq",get(left_obj,"/unit"),get(right_obj,"/unit")),compare("eq",get(left_obj,"/valueType"),get(right_obj,"/valueType"))))
    a=get(left,"/lineageEvidence",None);b=get(right,"/lineageEvidence",None)
    lineage_verified=and_(compare("eq",get(a,"/status",None),const("pinned")),compare("eq",get(b,"/status",None),const("pinned")),
        compare("ne",get(left,"/source/original/sha256"),get(right,"/source/original/sha256")),
        compare("ne",get(a,"/evidence/lineage"),get(b,"/evidence/lineage")),compare("ne",get(a,"/evidence/work"),get(b,"/evidence/work")))
    equal_anchor=and_(compare("ne",get(left,"/anchor",None),const(None)),compare("eq",get(left,"/anchor",None),get(right,"/anchor",None)))
    pair=branch(and_(get(left,"/eligible"),get(right,"/eligible"),{"op":"not","value":equal_anchor},
        compare("ne",record(source=get(left,"/source/original"),span=get(left,"/position")),
            record(source=get(right,"/source/original"),span=get(right,"/position"))),
        compare("eq",get(left,"/subject"),get(right,"/subject")),compare("eq",get(left,"/predicate"),get(right,"/predicate"))),
        bind([("time",call("factual.temporal-comparison",get(left,"/timeEvidence",None),get(right,"/timeEvidence",None))),
            ("overlap",compare("eq",var("time"),const("pinned-overlap"))),
            ("confirmed_scope",and_(var("overlap"),exact_identity,exact_objects))],
        branch(any_(and_(same_object,{"op":"not","value":same_polarity}),
            and_({"op":"not","value":same_object},positive_pair,compare("eq",get(left,"/predicate/cardinality"),const("single")))),
            record(kind=branch(compare("eq",var("time"),const("pinned-disjoint")),const("distinct-pinned-times"),
                branch(var("confirmed_scope"),const("contradictory-source-assertions"),const("potential-source-contradiction"))),left=left,right=right,
                attribution=const("original-source-assertions"),temporalOverlapEstablished=var("overlap"),timeComparison=var("time"),
                evidenceIndependenceEstablished=lineage_verified,requiresConfirmation=const(True)),
            branch(and_(same_object,same_polarity),record(kind=const("parallel-source-assertions"),left=left,right=right,
                distinctOriginals=compare("ne",get(left,"/source/original/sha256"),get(right,"/source/original/sha256")),
                evidenceIndependenceEstablished=lineage_verified,temporalOverlapEstablished=var("overlap"),timeComparison=var("time")),const(None)))),const(None))
    return {
        **factual_proof_functions(policy),
        **factual_inference_functions(policy),
        "factual.mention-anchor":function(["source","reading","id"],mention_anchor),
        "factual.mention-key":function(["source","reading","id","bindings","proofs"],identity),
        "factual.reconcile-relation":function(["source","reading","relation","bindings","proofs"],relation),
        "factual.reconcile-pair":function(["left","right"],pair),
        "factual.source-assertions":function(["source","bindings","proofs"],branch(
            compare("eq",get(source,"/resolution"),const("one-supported-source-reading")),bind([
                ("readings",filter_(get(source,"/alternatives"),"reading",get(reading,"/supported"))),
                ("reading",get(at(var("readings"),const(0)),"/reading")),
            ],map_(get(reading,"/relations"),"relation",call("factual.reconcile-relation",source,reading,rel,var("bindings"),var("proofs")))),const([]))),
    }


def factual_reconciliation_program(namespace,plan,operations):
    policy=plan["factual_reconciliation"]
    operation=operations[plan["factual_operation"]]
    inputs={"op":"input","path":""}
    request=get(inputs,"/sources")
    bindings=get(inputs,"/correspondences",[])
    proof_handles=get(inputs,"/proofHandles",[])
    invoked=map_(request,"request",get(native_invocation(namespace,operation,var("request")),"/result"))
    all_pairs=fold({"op":"range","start":const(0),"end":length(var("assertions"))},"i",const([]),
        concat(var("acc"),filter_(map_({"op":"range","start":{"op":"integer","operator":"add","args":[var("i"),const(1)]},
            "end":length(var("assertions"))},"j",call("factual.reconcile-pair",at(var("assertions"),var("i")),at(var("assertions"),var("j")))),
            "pair",compare("ne",var("pair"),const(None)))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":reconciliation_functions(policy),
        "body":bind([
            ("limits",require(and_(compare("gt",length(request),const(0)),compare("le",length(request),const(policy["maximumSources"])),
                compare("le",length(bindings),const(policy["maximumBindings"])),
                compare("le",length(proof_handles),const(policy["maximumBindings"]))),const(True),"bounded-factual-reconciliation-frontier")),
            ("observed",invoked),
            ("proofs",map_(proof_handles,"handle",call("factual.read-proof",var("handle")))),
            ("assertions",fold(var("observed"),"source",const([]),
                bind([("next",concat(var("acc"),call("factual.source-assertions",var("source"),bindings,var("proofs"))))],
                    require(compare("le",length(var("next")),const(policy["maximumClaims"])),var("next"),"bounded-actual-source-assertion-population")))),
            ("pairs",all_pairs),
            ("inferred",call("factual.derive-grounded",var("assertions"),var("pairs"))),
        ],record(schema=const("asterion.factual-reconciliation/1"),observed=var("observed"),assertions=var("assertions"),
            compared=var("pairs"),proofs=var("proofs"),authorityChanged=const(False),inferredConclusions=var("inferred"),
            correspondencesOwnerConfirmed=const(False),externalTruthAsserted=const(False)))}
