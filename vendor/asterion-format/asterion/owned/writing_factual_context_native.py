"""Use actual source analysis as attributed writing context, never canon."""
from .construction_native import and_
from .identification_native import filter_, keys
from .production_native import length, native_invocation
from .resolver_native import at, bind, branch, compare, const, function, get, map_, record, require, var


def factual_writing_functions(namespace,plan,operations):
    source_request=var("source_request")
    owned=plan.get("factual_context_operation")
    empty=const({"assertions":{},"conclusions":{},"unresolvedOriginals":[]})
    if owned is None:
        return {"writing.factual-context":function(["source_request"],require(compare("eq",source_request,const(None)),empty,
            "factual-Writing-context-needs-the-file-owned-source-analysis-operation"))}
    operation=operations[owned]
    actual=var("analysis")
    row=var("row")
    def indexed(value,domain):
        return {"op":"object","entries":map_(value,"row",{"op":"array","items":[
            {"op":"digest","domain":domain,"value":row},row]})}
    return {"writing.factual-context":function(["source_request"],branch(compare("eq",source_request,const(None)),empty,bind([
        ("analysis",get(native_invocation(namespace,operation,source_request),"/result")),
        ("no_authority",require(and_(compare("eq",get(actual,"/schema"),const("asterion.factual-reconciliation/1")),
            compare("eq",get(actual,"/externalTruthAsserted"),const(False)),
            compare("eq",get(actual,"/authorityChanged"),const(False))),const(True),"source-analysis-is-not-world-authority")),
        ("assertions",{"op":"unique","value":filter_(get(actual,"/assertions"),"row",get(row,"/eligible"))}),
        ("conclusions",{"op":"unique","value":get(actual,"/inferredConclusions")}),
        ("unresolved",map_(filter_(get(actual,"/observed"),"row",compare("ne",get(row,"/resolution"),const("one-supported-source-reading"))),
            "row",record(sha256=get(row,"/sourceSha256"),state=get(row,"/resolution")))),
        ("limited",require(compare("le",length(var("assertions")),const(plan["semantic_limits"]["maximum_references"])),
            const(True),"factual-source-claims-exceed-the-actual-Writing-reference-extent")),
        ("limited_conclusions",require(compare("le",length(var("conclusions")),const(plan["semantic_limits"]["maximum_references"])),
            const(True),"conditional-source-inferences-exceed-the-actual-Writing-reference-extent")),
    ],record(assertions=indexed(var("assertions"),"owned-E07-actual-source-assertion/1"),
        conclusions=indexed(var("conclusions"),"owned-E07-conditional-evidence-inference/1"),unresolvedOriginals=var("unresolved")))))}


def factual_claim_functions():
    body=var("claim")
    clause=var("clause")
    memory=var("memory")
    source_table=get(memory,"/factualContext/assertions",{})
    conclusions=get(memory,"/factualContext/conclusions",{})
    ref=get(body,"/reference")
    source=var("source")
    return {
        "semantic.check-source-assertion":function(["claim","clause","memory"],branch(compare("in",ref,keys(source_table)),bind([
            ("source",at(source_table,ref)),
            ("correct",and_(compare("in",get(clause,"/commitment"),const(["asserted","quoted"])),
                compare("eq",get(body,"/predicate"),get(source,"/predicate/property")),
                compare("eq",get(body,"/polarity"),get(source,"/assertion/polarity")),
                compare("eq",get(body,"/subject"),get(source,"/subject")),
                compare("eq",get(body,"/object"),get(source,"/object")))),
        ],record(status=branch(var("correct"),const("supported-attributed-source"),const("changed-attributed-source-assertion")),
            support=const([]),sourceAssertion=ref,sourceAnchor=get(source,"/anchor"),worldFactEstablished=const(False))),
            const({"status":"unavailable-attributed-source","support":[]}))),
        "semantic.check-conditional-source":function(["claim","clause","memory"],branch(compare("in",ref,keys(conclusions)),bind([
            ("source",at(conclusions,ref)),
            ("conditional",and_(compare("eq",get(clause,"/commitment"),const("hypothetical")),
                compare("eq",get(body,"/predicate"),get(source,"/property")),
                compare("eq",get(body,"/subject"),get(source,"/subject")),
                compare("eq",get(body,"/object"),get(source,"/object")))),
        ],record(status=branch(var("conditional"),const("supported-conditional-source"),const("unearned-unconditional-source-conclusion")),
            support=const([]),inference=ref,worldFactEstablished=const(False))),
            const({"status":"unavailable-conditional-source","support":[]}))),
    }
