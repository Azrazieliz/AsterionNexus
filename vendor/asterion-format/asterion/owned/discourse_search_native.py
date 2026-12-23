"""Owned learned plan search guided by actual pure native counterexamples."""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const, var, record, get, bind, call, compare, branch, map_, concat, merge, require, function
from .production_native import length, native_invocation
from .identification_native import filter_
from .narrative_native import both, negate


def discourse_search_functions(namespace, entries, plan):
    limits = plan["discourse_repair_limits"]
    if any(type(limits.get(key)) is not int or limits[key] <= 0 for key in ("maximum_revisions", "maximum_counterexamples", "context_capacity")):
        raise OwnedFault("unavailable_resource", "Native discourse correction needs its actual complete bounded profile")
    f = {}
    from .writing_variations_native import writing_variation_functions
    f.update(writing_variation_functions())
    f["discourse.step"] = function(["state", "memory", "captured", "protected"], branch(compare("gt", length(get(var("state"), "/candidates")), const(0)), var("state"), bind([
        ("extent", require(compare("le", length(get(var("state"), "/counterexamples")), const(limits["maximum_counterexamples"])), const(True), "complete-discourse-counterexample-frontier")),
        ("encoded", get(native_invocation(namespace, entries["context"], record(captured_context=merge(var("captured"), record(counterexamples=get(var("state"), "/counterexamples"))))), "/result")),
        ("decoded", get(native_invocation(namespace, entries["plan"], record(context_tensor=get(var("encoded"), "/context"), context_mask=get(var("encoded"), "/mask"), value_schema=call("narrative.schema", var("memory")))), "/result")),
        ("complete", require(get(var("decoded"), "/complete"), const(True), "complete-plausible-discourse-decoding-frontier")),
        ("attempts", map_(get(var("decoded"), "/values"), "proposal", record(proposal=var("proposal"),
            check={"op": "attempt", "value": call("narrative.apply", var("memory"), get(var("proposal"), "/value"), var("protected"))}))),
        ("candidates", map_(filter_(var("attempts"), "attempt", get(var("attempt"), "/check/accepted")), "attempt", merge(get(var("attempt"), "/proposal"), record(causal=get(var("attempt"), "/check/value"))))),
        ("rejected", map_(filter_(var("attempts"), "attempt", negate(get(var("attempt"), "/check/accepted"))), "attempt", record(value=get(var("attempt"), "/proposal/value"), error=get(var("attempt"), "/check/error")))),
    ], record(candidates=var("candidates"), counterexamples=var("rejected"), encoded=var("encoded"),
        trace=concat(get(var("state"), "/trace"), {"op": "array", "items": [record(rejected=var("rejected"), accepted=length(var("candidates")), decodePolicy=get(var("decoded"), "/decode_policy", None))]})))))
    f["discourse.frontier"] = function(["memory", "captured", "protected", "describe"], bind([
        ("state", {"op": "fold", "value": {"op": "range", "start": const(0), "end": const(limits["maximum_revisions"] + 1)}, "itemName": "iteration",
            "initial": const({"candidates": [], "counterexamples": [], "encoded": None, "trace": []}),
            "body": call("discourse.step", var("acc"), var("memory"), var("captured"), var("protected"))}),
        ("options",branch(var("describe"),call("writing.plan-options",get(var("state"),"/candidates"),var("memory"),var("captured")),const([]))),
    ], record(options=var("options"),candidates=get(var("state"),"/candidates"),
        encoded=get(var("state"), "/encoded"), trace=get(var("state"), "/trace"))))
    f["discourse.search"] = function(["memory", "captured", "protected", "seed", "deterministic", "choice"], bind([
        ("frontier",call("discourse.frontier",var("memory"),var("captured"),var("protected"),compare("ne",var("choice"),const(None)))),
        ("selected",branch(compare("eq",var("choice"),const(None)),
            call("choose",record(complete=const(True),values=get(var("frontier"),"/candidates")),var("seed"),var("deterministic")),
            call("writing.select-plan",get(var("frontier"),"/options"),var("choice")))),
    ],record(selected=var("selected"),encoded=get(var("frontier"),"/encoded"),trace=get(var("frontier"),"/trace"),
        alternatives=call("writing.distinct-plan-options",get(var("frontier"),"/options")))))
    return f
