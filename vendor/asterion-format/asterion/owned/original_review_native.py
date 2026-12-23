"""Compile an independently owned, source-selecting K01 review operation.

The policy is the reviewer's signed semantic correspondence catalog.  Its
rules describe actual Character operations and source/output pointer maps;
they do not authorize a candidate, predict its result, or copy any source
fragment into the operation inputs.  The runtime resolves the exact source
inventory before fitting and rejects incomplete or ambiguous coverage.
"""
from copy import deepcopy
from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function, unique
from .construction_native import and_, or_
from .production_native import length, integer
from .identification_native import object_

REQUIRED = ("geometry", "morphology", "semantic-identity", "feature-relationships",
            "materials", "appearance", "representations", "construction")
ROLES = REQUIRED + ("articulation", "clothing", "weapons", "equipment", "voice")


def pointer(value, *, source=False):
    if not isinstance(value, str) or not value.startswith("/") or len(value) > 4096:
        raise OwnedFault("invalid_original_review", "Actual bounded native pointer required")
    if source and not (value == "/candidate/native" or
                       value.startswith(("/candidate/native/", "/realization/result/objects/"))):
        raise OwnedFault("invalid_original_review", "Source rule is outside retained original native construction")
    return value


def review_policy(value):
    if not isinstance(value, dict) or set(value) != {"rules", "maximumFragments", "evidence"}:
        raise OwnedFault("invalid_original_review", "Independent review requires its own approved correspondence rules")
    rows = value["rules"]
    if not isinstance(rows, list) or not 1 <= len(rows) <= 256:
        raise OwnedFault("invalid_original_review", "Bounded independent source correspondence catalog")
    if type(value["maximumFragments"]) is not int or not 1 <= value["maximumFragments"] <= 256:
        raise OwnedFault("invalid_original_review", "Actual bounded preservation comparison frontier")
    if not isinstance(value["evidence"], list) or not value["evidence"] or any(
        not isinstance(root, str) or len(root) != 64 or any(c not in "0123456789abcdef" for c in root)
        for root in value["evidence"]
    ):
        raise OwnedFault("invalid_original_review", "Correspondence rules require independently retained review evidence")
    ids = set()
    for row in rows:
        if not isinstance(row, dict) or row.get("role") not in ROLES or row.get("match") not in ("exact", "descendants"):
            raise OwnedFault("invalid_original_review", "Each rule must identify the actual preservation role and applicability")
        key = row.get("id")
        if not isinstance(key, str) or not key or len(key) > 128 or key in ids:
            raise OwnedFault("invalid_original_review", "Unique independent correspondence rule required")
        ids.add(key)
        pointer(row.get("sourcePrefix"), source=True)
        if row.get("disposition") == "context":
            if set(row) != {"id","role","match","sourcePrefix","disposition","reason"} or not isinstance(row["reason"], str) or not row["reason"].strip():
                raise OwnedFault("invalid_original_review", "Context disposition requires an actual independent reason")
            continue
        base_fields = {"id","role","match","sourcePrefix","disposition","outputPrefix","identities","task"}
        if row.get("disposition") != "compare" or not base_fields <= set(row) or set(row) - base_fields - {"correspondence"}:
            raise OwnedFault("invalid_original_review", "Actual comparison binding required")
        pointer(row["outputPrefix"])
        if "correspondence" in row:
            correspondence = row["correspondence"]
            if (not isinstance(correspondence, dict) or set(correspondence) != {"schema","evidence","rules"}
                    or correspondence["schema"] != "asterion.native-preservation-correspondence/1"
                    or not isinstance(correspondence["evidence"], list) or not correspondence["evidence"]
                    or any(root not in value["evidence"] for root in correspondence["evidence"])
                    or not isinstance(correspondence["rules"], list) or not 1 <= len(correspondence["rules"]) <= 4096):
                raise OwnedFault("invalid_original_review", "Representation correspondence requires independent evidence and a bounded total map")
            # The native verifier validates exact disjoint mappings, complete
            # source coverage, invertibility and actual measured residuals.
            for mapping in correspondence["rules"]:
                if not isinstance(mapping, dict) or set(mapping) != {"sourcePointer","targetPointer","law"}:
                    raise OwnedFault("invalid_original_review", "Explicit source and target native correspondence required")
                for name in ("sourcePointer","targetPointer"):
                    if mapping[name] != "":
                        pointer(mapping[name])
                if not isinstance(mapping["law"], dict) or mapping["law"].get("kind") not in (
                        "exact", "keyed-rows", "semantic-symbol", "affine-coordinate"):
                    raise OwnedFault("invalid_original_review", "Unknown independent correspondence law")
        task = row["task"]
        if (not isinstance(task, dict) or set(task) - {"derivative","operation","inputs","inputBindings","seed","maximumWork","memoryBytes","maximumDepth","maximumBranches"}
                or task.get("derivative") != "K01" or not isinstance(task.get("operation"), str)
                or not task["operation"].startswith("character.") or not isinstance(task.get("inputs"), dict)
                or "seed" not in task):
            raise OwnedFault("invalid_original_review", "Actual independently authored Character exercise required")
        if row["role"] == "geometry" and (task["operation"] != "character.geometry" or
                                          not (row["outputPrefix"] == "/native" or row["outputPrefix"].startswith("/native/"))):
            raise OwnedFault("invalid_original_review", "Geometry preservation exercises the actual native geometry export")
        for bound in ("maximumWork","memoryBytes","maximumDepth","maximumBranches"):
            if type(task.get(bound)) is not int or task[bound] <= 0:
                raise OwnedFault("invalid_original_review", "Exercise resource bounds must be explicit", field=bound)
        if not isinstance(row["identities"], dict) or any(
            not isinstance(k,str) or not k or not isinstance(v,str) or not v for k,v in row["identities"].items()
        ):
            raise OwnedFault("invalid_original_review", "Actual semantic relocation mapping required")
        bindings = task.get("inputBindings", {})
        if not isinstance(bindings, dict) or any(
            not isinstance(p,str) or not (p in ("/candidate/object","/candidate/namespace","/identity") or
                p.startswith(("/candidateProfile/data/constructionIdentityMap/","/candidateProfile/content/","/candidateProfile/data/character/representations/")))
            for p in bindings.values()
        ):
            raise OwnedFault("invalid_original_review", "Candidate selectors must select actual owned identities, not expected answers")
    return deepcopy(value)


def selector_program(policy):
    policy = review_policy(policy)
    request = {"op":"input","path":"/request"}
    fragment, rule = var("fragment"), var("rule")
    path = get(fragment,"/sourcePointer")
    prefix = get(rule,"/sourcePrefix")
    starts = branch(compare("gt",length(path),length(prefix)),
        and_(compare("eq",{"op":"text.slice","value":path,"start":const(0),"end":length(prefix)},prefix),
            compare("eq",{"op":"text.slice","value":path,"start":length(prefix),
                           "end":integer("add",length(prefix),const(1))},const("/"))),const(False))
    applicable = and_(compare("eq",get(fragment,"/role"),get(rule,"/role")),
        or_(compare("eq",path,prefix),and_(compare("eq",get(rule,"/match"),const("descendants")),starts)))
    selected = {"op":"filter","value":const(policy["rules"]),"itemName":"rule","body":applicable}
    task_id = concat(const("original-preservation/"),get(rule,"/id"))
    suffix = {"op":"text.slice","value":path,"start":length(prefix),"end":length(path)}
    compare_binding = record(role=get(fragment,"/role"),sourcePointer=path,task=task_id,
        outputPointer=concat(get(rule,"/outputPrefix"),suffix),identities=get(rule,"/identities"),correspondence=get(rule,"/correspondence",None))
    context_binding = require(compare("eq",get(fragment,"/contextEligible"),const(True)),
        record(sourcePointer=path,sourceDigest=get(fragment,"/digest"),reason=get(rule,"/reason")),
        "actual-context-eligible-original-fragment")
    functions = {"select.original":function(["fragment"],bind([
        ("matches",selected),
        ("rule",require(compare("eq",length(var("matches")),const(1)),at(var("matches"),const(0)),
                        "one-independent-source-to-operative-correspondence")),
    ],branch(compare("eq",get(rule,"/disposition"),const("compare")),
        record(disposition=const("compare"),binding=compare_binding,task=merge(get(rule,"/task"),record(id=task_id))),
        record(disposition=const("context"),context=context_binding))))}
    results = var("results")
    comparisons = {"op":"filter","value":results,"itemName":"row","body":compare("eq",get(var("row"),"/disposition"),const("compare"))}
    contexts = {"op":"filter","value":results,"itemName":"row","body":compare("eq",get(var("row"),"/disposition"),const("context"))}
    observed_roles = unique(map_(comparisons,"row",get(var("row"),"/binding/role")))
    missing_roles = {"op":"filter","value":const(list(REQUIRED)),"itemName":"role","body":
        {"op":"not","value":compare("in",var("role"),observed_roles)}}
    body = require(and_(compare("eq",get(request,"/schema"),const("asterion.original-character-review-request/1")),
                        compare("eq",get(request,"/derivative"),const("K01")),
                        compare("eq",get(request,"/inventory/schema"),const("asterion.original-character-source-inventory/1")),
                        compare("le",length(get(request,"/inventory/rows")),const(policy["maximumFragments"]))),
        bind([("results",map_(get(request,"/inventory/rows"),"fragment",call("select.original",fragment)))],
            record(selection=record(schema=const("asterion.original-character-review-selection/1"),
                sourceRoot=get(request,"/sourceRoot"),templateDigest=get(request,"/templateDigest"),
                tasks=unique(map_(comparisons,"row",get(var("row"),"/task"))),
                preservation=record(bindings=map_(comparisons,"row",get(var("row"),"/binding")),
                    retainedContext=map_(contexts,"row",get(var("row"),"/context")),
                    unavailable=object_(missing_roles,"role",var("role"),
                        const("No intrinsic fragment of this role is present in the independently inspected source inventory."))),
                independentlyAccepted=const(False)))), "exact-original-review-request")
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
