"""Actual owned taxonomy-leaf construction, with literal/canonical separation.

A selected leaf's generators and validators execute under the file's existing
native authority. Their actual fragments become the joint constructor's native
inputs. The original taxonomy and frozen selection stay unchanged. No operation
name, descriptive fragment, or generated success flag substitutes for a call.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len, Merge, Concat,
    Both, Require, Program, keyed, fail, owned_profile_domain,
)


def _fit_practice_value(pairs, parameter, budget):
    """Constrained likelihood on a declared scalar native interval.

    Unit variance in interval coordinates. Each accepted observation contributes
    a Gaussian term and a conditional choice against its paired invalid value.
    Their sum has a monotone loss derivative; retain both boundary optima.
    """
    from math import exp, fsum
    from .knowledge_providers import finite
    low, high = finite(parameter["minimum"]), finite(parameter["maximum"])
    width = finite(high - low)
    if width <= 0 or not pairs or any(not (low <= finite(a) <= high and low <= finite(z) <= high) or a == z
                                      for a, z in pairs):
        fail("unidentified_practice_parameter", "Require actual contrasting pairs in the signed fit domain")
    normalized = [((a - low) / width, (z - low) / width) for a, z in pairs]
    lower, upper = 0., 1.
    for _ in range(56):
        budget.charge(work=len(normalized))
        x = (lower + upper) * .5
        derivative = fsum(x - a + (z - a) / (1 + exp(.5 * ((z - x)**2 - (a - x)**2)))
                          for a, z in normalized)
        if derivative > 0:
            upper = x
        else:
            lower = x
    return min(high, max(low, low + width * ((lower + upper) * .5)))


def _common_practice_graph(graphs, concepts, bound, budget):
    """Intersect aligned port neighbourhoods, not whole exemplar identities."""
    from .owned.contracts import canonical
    nodes, edges = {}, {}
    fixed = ("type", "role", "units", "frame", "shape", "lineage", "semanticAnchor", "concept", "ports")
    for graph in graphs:
        if (not isinstance(graph, dict) or not isinstance(graph.get("nodes"), dict) or
                not isinstance(graph.get("relations"), dict) or len(graph["nodes"]) > bound["maximumGraphNodes"]):
            fail("invalid_practice_graph", "Expected scoped aligned native nodes and incidence")
    for table, selected in (("nodes", nodes), ("relations", edges)):
        common = set.intersection(*(set(graph[table]) for graph in graphs))
        for anchor in sorted(common):
            rows = [graph[table][anchor] for graph in graphs]
            budget.charge(work=len(rows))
            if any(not isinstance(row, dict) or row.get("id", anchor) != anchor or "variables" in row
                   or not row.get("type") or not row.get("role") for row in rows):
                fail("untyped_practice", "A practice role must name its real aligned native type and role", anchor=anchor)
            if len({canonical({k: row[k] for k in fixed if k in row}) for row in rows}) != 1:
                fail("unaligned_practice", "Cannot abstract an incompatible role, unit, frame, lineage or incidence", anchor=anchor)
            if table == "relations":
                ports = rows[0].get("ports")
                if not isinstance(ports, dict) or not ports or any(not isinstance(v, str) or v not in nodes for v in ports.values()):
                    fail("unbound_practice_incidence", "Every shared relation requires actual common endpoints", anchor=anchor)
            elif "ports" in rows[0]:
                fail("unbound_practice_incidence", "Practice incidence belongs to the aligned relation, not an ignored node field")
            selected[anchor] = rows
    # Only consume the common connected component with the real source roles.
    # Unrelated background components and single-example embellishment are not rules.
    source = {node: rows[0]["concept"] for node, rows in nodes.items()
              if isinstance(rows[0].get("concept"), str) and rows[0]["concept"] in concepts}
    if set(source.values()) != concepts:
        fail("missing_practice_concept", "Practice omits a required native concept role")
    adjacency = {key: set() for key in nodes}
    for name, rows in edges.items():
        for target in rows[0]["ports"].values():
            adjacency[target].add(name)
    frontier, visited, used = [min(source)], set(), set()
    while frontier:
        n = frontier.pop()
        if n in visited:
            continue
        visited.add(n)
        if len(visited) > bound["maximumRegionNodes"]:
            fail("resource_exhausted", "A connected practice production exceeds the declared region budget")
        for name in adjacency[n] - used:
            used.add(name)
            targets = edges[name][0]["ports"]
            budget.charge(work=len(targets))
            frontier.extend(targets.values())
    if not used or not set(source) <= visited:
        fail("detached_practice_concept", "The required roles do not share a connected replacement")
    return {"nodes": {k: nodes[k] for k in sorted(visited)}, "relations": {k: edges[k] for k in sorted(used)}}


def induce_practice_rules(methodology, evidence, item, budget):
    """Resolve signed K02 alignedPractice requests into ordinary DPO rules.

    Only granted, byte-verified native practice can supply a training pair.
    The existing mutation archive and rewrite export receive the same rule.
    No inferred production, fitted scalar or witness is an admission decision.
    """
    from .knowledge_providers import at_pointer, pointer_segment, source_pin
    from .owned.contracts import canonical, digest
    raw = methodology["rules"]
    if not any("alignedPractice" in rule for rule in (raw.values() if isinstance(raw, dict) else raw)):
        return
    rules = keyed(raw)
    targets = [key for key, rule in rules.items() if "alignedPractice" in rule]
    archive = methodology["archiveSearch"]
    prefix = archive["crossover"]["graphPath"]
    parameters = {row["path"]: row for row in archive["mutations"]["parameters"]}
    indexed = {row["root"]: row for row in evidence}
    for key in targets:
        rule = rules[key]
        request = rule.pop("alignedPractice")
        if (not isinstance(request, dict) or set(request) != {"roots", "review", "fitPaths"} or
                set(rule) & {"left", "right", "removeNodes", "removeRelations", "practiceWitness"} or
                key not in archive["mutations"]["rules"]):
            fail("unbound_practice", "Induction needs a single source of truth and a live archive destination", rule=key)
        roots, review, paths = request["roots"], request["review"], request["fitPaths"]
        if (not isinstance(review, dict) or set(review) != {"withheldCombinations", "roleInterfaces", "interventions", "population"}
                or not all(isinstance(v, str) and v in item.obligations for v in review.values()) or len(set(review.values())) != 4):
            fail("unbound_practice_review", "Induced productions require separate Creator verifier obligations", rule=key)
        if (not isinstance(roots, list) or len(roots) < 2 or not all(isinstance(v, str) for v in roots)
                or len(set(roots)) != len(roots) or not set(roots) <= set(indexed) & set(item.evidence_roots) & set(archive["evidence"])):
            fail("ungranted_practice", "Aligned practice requires distinct pinned construction sources", rule=key)
        if not isinstance(paths, list) or any(not isinstance(p, str) or p not in parameters or not p.startswith(prefix + "/")
                                               for p in paths) or len(set(paths)) != len(paths):
            fail("unbound_practice_parameter", "Fit only the Methodology's actual graph mutation coordinates")
        joint = rule.get("jointConcepts", [])
        if (not isinstance(joint, list) or not joint or any(not isinstance(name, str) for name in joint)
                or len(set(joint)) != len(joint) or not set(joint) <= methodology["taxonomy"]["entries"].keys()):
            fail("unbound_practice_concept", "Practice must bind actual canonical local leaves")
        records = [indexed[root] for root in roots]
        if (len({row["sha256"] for row in records}) != len(records) or any(
                row.get("role") != "methodology-comparative-practice" or row.get("partition") not in ("fit", "train")
                or row.get("mime") != "application/asterion-native+json" or not isinstance(row.get("native"), dict)
                or row["native"].get("rule") != key or type(row.get("bytes")) is not int or row["bytes"] <= 0
                or not all(isinstance(row["native"].get(field), dict) for field in (("left", "right", "invalid") if paths else ("left", "right")))
                for row in records)):
            fail("unavailable_practice", "Never induce a rule from labels, duplicate bytes or protected review cases")
        amount = sum(1 + row["bytes"] for row in records)
        budget.charge(work=amount, reserve=8 * amount)
        try:
            examples = [row["native"] for row in records]
            captures, fits = {}, {}

            def unify(values, path, scope, side, depth=0):
                # N-ary anti-unification: an identical ordered substitution in
                # the same typed scope always denotes the same variable.
                budget.charge(work=len(values))
                if depth > 48:
                    fail("resource_exhausted", "Practice attribute nesting exceeds the bounded DPO pattern")
                first = values[0]
                if side == "right" and prefix + path in paths:
                    parameter = parameters[prefix + path]
                    field = path.split("/", 4)[3] if depth else "id"
                    if parameter["role"] != scope["role"] or field in ("id", "type", "role", "units", "frame", "shape",
                            "lineage", "semanticAnchor", "concept", "ports"):
                        fail("unbound_practice_parameter", "Fit cannot alter or cross a native role boundary")
                    pairs = []
                    for value, example in zip(values, examples):
                        anchor = "/" + "/".join(path.split("/")[1:3])
                        valid = at_pointer(example["right"], anchor)
                        invalid = at_pointer(example["invalid"], anchor)
                        if not isinstance(invalid, dict) or any(valid.get(k) != invalid.get(k) for k in
                                ("type", "role", "units", "frame", "shape", "lineage", "semanticAnchor", "concept", "ports")):
                            fail("unaligned_practice", "Invalid comparison must measure the same native role")
                        pairs.append((value, at_pointer(example["invalid"], path)))
                    fitted = _fit_practice_value(pairs, parameter, budget)
                    fits[prefix + path] = fitted
                    return fitted
                if isinstance(first, dict):
                    if any(not isinstance(v, dict) or set(v) != set(first) for v in values) or any(k.startswith("$") for k in first):
                        fail("untyped_practice", "No pattern escapes or unmatched object fields in observed practice")
                    return {k: unify([v[k] for v in values], path + "/" + pointer_segment(k), scope, side, depth + 1)
                            for k in sorted(first) if depth or k != "id"}
                if isinstance(first, list):
                    if any(not isinstance(v, list) or len(v) != len(first) for v in values):
                        fail("unaligned_practice", "Practice array coordinates must correspond")
                    return [unify([v[i] for v in values], path + "/" + str(i), scope, side, depth + 1) for i in range(len(first))]
                column = tuple(map(canonical, values))
                if len(set(column)) == 1:
                    return first
                kind = {bool: "boolean", str: "string", int: "integer", float: "number"}.get(type(first))
                if not kind or not all(type(value) is type(first) for value in values):
                    fail("unaligned_practice", "No substitution across incompatible native attribute types", path=path)
                token = (canonical(scope), kind, column)
                if token not in captures:
                    if side == "right":
                        fail("unbound_practice_value", "A varying output needs a captured input or an actual comparative fit", path=path)
                    captures[token] = "practice-" + str(len(captures))
                return {"$var": captures[token], "$type": kind}

            for side in ("left", "right"):
                region = _common_practice_graph([e[side] for e in examples], set(joint), archive["bounds"], budget)
                rule[side] = {"nodes": {}, "relations": {}}
                for table, entries in region.items():
                    for anchor, values in entries.items():
                        scope = {k: values[0].get(k) for k in ("type", "role", "units", "frame", "shape", "lineage")}
                        rule[side][table][anchor] = unify(values, "/" + table + "/" + pointer_segment(anchor), scope, side)
            left, right = rule["left"], rule["right"]
            if set(fits) != set(paths) or left == right:
                fail("unidentified_practice", "Require a material replacement with every fit in its actual output")
            for table in ("nodes", "relations"):
                for anchor in left[table].keys() & right[table].keys():
                    if any(left[table][anchor].get(k) != right[table][anchor].get(k) for k in
                           ("type", "role", "units", "frame", "shape", "lineage", "semanticAnchor", "concept")):
                        fail("incompatible_practice_interface", "Replace an incompatible role with a new anchor, not a hidden retag")
            role_trace = {leaf: {side: [anchor for anchor, node in rule[side]["nodes"].items()
                                      if node.get("concept") == leaf] for side in ("left", "right")} for leaf in joint}
            rule["removeNodes"] = sorted(left["nodes"].keys() - right["nodes"].keys())
            rule["removeRelations"] = sorted(left["relations"].keys() - right["relations"].keys())
            rule["practiceWitness"] = {"inputs": [{"root": r["root"], "sha256": r["sha256"], "pin": source_pin(r),
                "alignedDigest": digest(r["native"])} for r in records], "captures": len(captures),
                "roleTrace": role_trace, "pairedLikelihood": fits, "requiredReview": review, "independentAcceptance": False}
            budget.charge(output=len(canonical(rule)))
        finally:
            budget.release(8 * amount)
    methodology["rules"] = rules


# F05 is a specialist rule, never an additional dependency of Character
# Creation, ordinary Artwork or a non-Grand Methodology.
PREDECESSORS = ("Base", "Alter", "Awakened", "Berserker")


def predecessor_slots(methodology):
    policy = methodology.get("selectionPolicy", {})
    if "grandConvergence" not in policy:
        return []
    spec = policy["grandConvergence"]
    if (policy.get("phaseOnePopulation") == 15 or not isinstance(spec, dict) or
            set(spec) != {"familyPath", "formPath", "definingRoles"} or
            not all(isinstance(spec[key], str) and spec[key].startswith("/") and len(spec[key]) > 1
                    for key in ("familyPath", "formPath")) or spec["familyPath"] == spec["formPath"] or
            not isinstance(spec["definingRoles"], dict) or set(spec["definingRoles"]) != set(PREDECESSORS)):
        fail("invalid_convergence_scope", "Grand Convergence requires four existing forms and signed identity and feature selectors")
    for role, names in spec["definingRoles"].items():
        if (not isinstance(names, list) or not names or not all(isinstance(n, str) and n.strip() for n in names)
                or len(set(names)) != len(names)):
            fail("invalid_predecessor_features", "Each form needs its actual defining native feature roles", form=role)
    from .knowledge_providers import ordinary_contract
    contract = ordinary_contract("character", "correspondence", ["feature", "representation"],
        ["feature", "correspondences", "receiverModified", "authority"], nullable=["representation"])
    return [{"id": "grand" + role, "label": role + " · existing Character form",
             "required": True, "multiple": False, "profileObject": True, "requiresQuery": True,
             "semanticRole": "asterion:character/feature", "requiredProfile": "K01",
             "requiredOperation": "character.correspondence", "requiredContract": deepcopy(contract)}
            for role in PREDECESSORS]


def methodology_source_slots(methodology):
    """Signed generic exact-profile inputs, distinct from taxonomy occurrences."""
    declared = methodology.get("sourceSlots", [])
    if not isinstance(declared, list):
        fail("invalid_source_slots", "Source slots must be an ordered list")
    slots = predecessor_slots(methodology) + deepcopy(declared)
    identities = [slot.get("id") for slot in slots]
    if any(not isinstance(i, str) or not i or not i.isalnum() for i in identities) or len(identities) != len(set(identities)):
        fail("invalid_source_slots", "Source slot identities must be unique alphanumeric input names")
    if set(identities) & {"instruction","selections","controls","count","context","producer","maximumRepairs","seed"}:
        fail("invalid_source_slots", "Source slot cannot shadow a production input")
    for slot in declared:
        if (not slot.get("label") or type(slot.get("required")) is not bool or type(slot.get("multiple")) is not bool
                or slot.get("requiredProfile") != "K01" or slot.get("requiredOperation") != "character.correspondence"
                or slot.get("profileObject") is not True or slot.get("requiresQuery") is not True
                or slot.get("sourcePointer") != "/payload/data/character"):
            fail("invalid_source_slot", "Exact source profiles require an authenticated native query")
    return slots


def methodology_source_evidence(methodology):
    """Dereference the signed exact profile, not caller-provided identity text."""
    from .knowledge_providers import native_request_scope
    def read(slot, handle):
        query = {"op": "native.query", "request": Merge(native_request_scope(handle, required=("namespace","revision")),
            R(operation=C("get"), kind=C("objects"), id=G(handle,"/object"), limit=C(1)))}
        page=V("sourcePage")
        record=V("sourceRecord")
        return L([("sourcePage",query),("sourceRecord",At(Require(Both(
            Q("eq",G(page,"/namespace"),G(handle,"/namespace")),Q("eq",G(page,"/revision"),G(handle,"/revision")),
            Q("eq",Len(G(page,"/records")),C(1))),G(page,"/records"),"read-pinned-profile"),C(0)))],
            Require(Both(Q("eq",G(record,"/id"),G(handle,"/object")),Q("eq",G(record,"/type"),C("asterion:profile")),
                Q("eq",Len(G(record,"/payload/content/character.identity",C([]))),C(1)),
                Q("eq",G(handle,"/operation"),C(slot["requiredOperation"])),
                Q("ne",G(record,slot["sourcePointer"],C(None)),C(None))),
                R(source=R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(handle,"/object"),operation=G(handle,"/operation")),
                    profile=C(slot["requiredProfile"]),character=G(record,slot["sourcePointer"])), "exact-source-profile-required"))
    values={}
    for slot in methodology.get("sourceSlots",[]):
        source=G(I(""),"/"+slot["id"],C(None))
        if slot["multiple"]:
            source=T(Q("eq",source,C(None)),C([]),source)
            resolved=Map(source,read(slot,V("sourceHandle")),"sourceHandle")
            values[slot["id"]]=Require(Q("gt",Len(source),C(0)),resolved,"required-source-profiles") if slot["required"] else resolved
        else:
            resolved=read(slot,source)
            values[slot["id"]]=Require(Q("ne",source,C(None)),resolved,"required-source-profile") if slot["required"] else T(Q("eq",source,C(None)),C(None),resolved)
    evidence=R(**values)
    requirements=methodology.get("sourceRequirements",{})
    conditions=[]
    selected=Map(V("bindings"),G(V("item"),"/identity"))
    if "originalAlternative" in requirements:
        role=requirements["originalAlternative"]
        original=G(I(""),"/nativeInputs/"+role["inputRole"],C([]))
        count=Len(original)
        source=G(V("verifiedSourceEvidence"),"/"+role["slot"])
        conditions.append(T(Q("eq",source,C(None)),
            T(Q("eq",count,C(1)),Both(Q("eq",G(At(original,C(0)),"/state"),C("observed_input")),
                Q("eq",G(At(original,C(0)),"/object"),G(At(original,C(0)),"/resource"))),C(False)),
            Q("eq",count,C(0))))
        evidence=Merge(evidence,R(originalInput=original))
    if "featureRoster" in requirements:
        from .knowledge_providers import Entries
        rule=requirements["featureRoster"]
        locks=G(I(""),"/"+rule["input"],C([]))
        parent=G(V("verifiedSourceEvidence"),"/"+rule["slot"])
        source=G(parent,"/source")
        features=G(parent,"/character/features")
        identities=Map(Entries(features),At(V("item"),C(0)))
        states=C([row["id"] for row in rule["states"]])
        valid=Filter(locks,Both(Q("eq",G(V("item"),"/namespace"),G(source,"/namespace")),
            Q("eq",G(V("item"),"/revision"),G(source,"/revision")),Q("in",G(V("item"),"/feature"),identities),
            Q("in",G(V("item"),"/state"),states)))
        distinct=Len({"op":"unique","value":Map(locks,G(V("item"),"/feature"))})
        conditions.append(Both(Q("eq",Len(valid),Len(locks)),Q("eq",distinct,Len(locks))))
        verified=Map(locks,R(id=G(V("item"),"/feature"),state=G(V("item"),"/state"),source=source,
            feature=At(features,G(V("item"),"/feature"))))
    if "selectedGroup" in requirements:
        group=requirements["selectedGroup"]
        length=Len(Filter(selected,Q("in",V("item"),C(group["identities"]))))
        conditions.append(Both(Q("ge",length,C(group["minimum"])),Q("le",length,C(group["maximum"]))))
    if "conditionalFamily" in requirements:
        rule=requirements["conditionalFamily"]
        forms=G(V("verifiedSourceEvidence"),"/"+rule["slot"])
        family=G(At(forms,C(0)),"/character"+rule["familyPath"])
        distinct=Len({"op":"unique","value":Map(forms,G(V("item"),"/character"+rule["identityPath"]))})
        roles=Map(forms,G(V("item"),"/character"+rule["formPath"]))
        required=rule["requiredForms"]
        primary=G(V("verifiedSourceEvidence"),"/"+rule["primary"]+"/character")
        primary_family=G(primary,rule["familyPath"],G(primary,rule["identityPath"]))
        validated=Both(Q("eq",primary_family,family),Q("eq",Len(forms),C(len(required))),Q("eq",distinct,C(len(required))),
            Q("gt",Len(family),C(0)),Q("eq",Len(Filter(forms,Q("eq",G(V("item"),"/character"+rule["familyPath"]),family))),C(len(required))),
            *[Q("in",C(role),roles) for role in required])
        conditions.append(T(Q("in",C(rule["identity"]),selected),
            T(Q("eq",Len(forms),C(len(required))),validated,C(False)),C(True)))
    if "lineage" in requirements:
        rule=requirements["lineage"]
        parent=G(V("verifiedSourceEvidence"),"/"+rule["parent"]+"/character")
        original=G(V("verifiedSourceEvidence"),"/"+rule["original"]+"/character")
        parent_id=G(parent,rule["identityPath"]);original_id=G(original,rule["identityPath"])
        conditions.append(T(Q("eq",parent_id,original_id),C(True),
            Q("eq",G(parent,rule["familyPath"],C(None)),original_id)))
    actual=V("verifiedSourceEvidence")
    if "featureRoster" in requirements:
        actual=Merge(actual,R(featureLocks=verified))
    return L([("verifiedSourceEvidence",evidence)],Require(Both(*conditions),actual,
        "signed-source-relationship-requirements")) if conditions else evidence


def selection_inputs(methodology):
    return R(selections=I("/selections"), count=I("/count"), seed=I("/seed"),
             **{slot["id"]: I("/" + slot["id"]) for slot in predecessor_slots(methodology)})


def with_predecessors(methodology, selected):
    """Read the actual four signed K01 sources before any Grand construction.

    A plain label, path, caller-supplied native fragment, image or projected
    future Form cannot substitute for a pinned, operative Character. Query only
    the allotted profiles and retain their relevant native feature results.
    Each source becomes an independent intervention slot, not a taxonomy leaf.
    """
    from .knowledge_providers import Entries, Range, Z, native_request_scope
    if not predecessor_slots(methodology):
        return selected
    spec = methodology["selectionPolicy"]["grandConvergence"]
    def read(role):
        handle, feature = V("sourceForm"), V("sourceFeature")
        query = {"op": "native.query", "request": Merge(native_request_scope(handle, required=("namespace", "revision")),
            R(operation=C("get"), kind=C("objects"), id=G(handle, "/object"), limit=C(1)))}
        invoke = {"op": "native.invoke", "request": Merge(native_request_scope(handle),
            R(expectedContract=C("asterion.character.correspondence/1"), inputs=R(feature=G(feature, "/id"), representation=C(None))))}
        feature_row = L([("reply", invoke), ("actual", G(V("reply"), "/result"))],
            Require(Both(Q("eq", G(V("actual"), "/receiverModified"), C(False)), Q("eq", G(V("actual"), "/feature"), feature),
                Q("ne", G(feature, "/native", C(None)), C(None)), Q("gt", Len(G(V("actual"), "/correspondences")), C(0)),
                Q("eq", G(V("reply"), "/namespace"), G(handle, "/namespace")),
                Q("eq", G(V("reply"), "/revision"), G(handle, "/revision")),
                Q("eq", G(V("actual"), "/authority"), G(V("character"), "/authority")),
                Q("ne", G(V("reply"), "/receipt", C(None)), C(None))),
                R(feature=feature, correspondences=G(V("actual"), "/correspondences"), authority=G(V("actual"), "/authority"),
                  receipt=G(V("reply"), "/receipt")), "actual-" + role + "-feature-and-evidence"))
        features = Map(Entries(G(V("character"), "/features")), At(V("item"), C(1)))
        matched = Filter(V("available"), Q("eq", G(V("item"), "/role"), V("requiredRole")))
        actual = Map(C(spec["definingRoles"][role]), L([("matches", matched)],
            Require(Q("gt", Len(V("matches")), C(0)), Map(V("matches"), feature_row, "sourceFeature"),
                "missing-defining-" + role + "-feature")), "requiredRole")
        return L([("sourceForm", I("/grand" + role)), ("page", query),
            ("record", At(Require(Both(Q("eq", G(handle, "/operation"), C("character.correspondence")),
                Q("eq", G(V("page"), "/namespace"), G(handle, "/namespace")),
                Q("eq", G(V("page"), "/revision"), G(handle, "/revision")),
                Q("eq", Len(G(V("page"), "/records")), C(1))), G(V("page"), "/records"),
                "read-the-actual-" + role + "-Character-profile"), C(0))),
            ("character", Require(Both(Q("eq", G(V("record"), "/id"), G(handle, "/object")),
                Q("eq", G(V("record"), "/type"), C("asterion:profile")),
                Q("eq", Len(G(V("record"), "/payload/content/character.identity")), C(1))),
                G(V("record"), "/payload/data/character"), "pinned-" + role + "-K01")),
            ("identity", G(V("character"), "/identity")),
            ("family", G(V("identity"), spec["familyPath"])), ("form", G(V("identity"), "/canonicalForm")),
            ("available", features)],
            Require(Both(Q("eq", G(V("identity"), spec["formPath"]), C(role)),
                G({"op": "match", "value": V("family"), "pattern": {"$var": "familyId", "$type": "string"}}, "/matched"),
                G({"op": "match", "value": V("form"), "pattern": {"$var": "formId", "$type": "string"}}, "/matched"),
                Q("gt", Len(V("family")), C(0)), Q("gt", Len(V("form")), C(0))),
                R(role=C(role), identity=V("form"), family=V("family"), features=actual,
                    source=R(namespace=G(handle, "/namespace"), revision=G(handle, "/revision"), object=G(handle, "/object"))),
                "require-existing-" + role + "-not-a-hypothetical-form"))
    forms = V("predecessors")
    pin_count = lambda path: Len({"op": "unique", "value": Map(forms, G(V("item"), path))})
    family = G(At(forms, C(0)), "/family")
    valid = Both(Q("eq", pin_count("/identity"), C(4)), Q("eq", pin_count("/source/namespace"), C(4)),
        Q("eq", Len(Filter(forms, Q("eq", G(V("item"), "/family"), family))), C(4)))
    # Optional additional primary concepts remain bound. Forms alone do not
    # consume a random taxonomy draw or invent a fifth input.
    empty = R(state=C("bound-selection"), candidates=Map(Range(C(0), I("/count")),
        R(index=V("item"), group=C(None), bindings=C([]), frozen=C(True))), seed=I("/seed"),
        replacementAcrossCandidates=C(True), taxonomyUnchanged=C(True), producedArtwork=C(False), selections=C([]))
    ordinary = T(Q("eq", Len(I("/selections")), C(0)), empty, selected)
    source_selections = Map(forms, R(kind=C("character-predecessor"), state=C("bound"),
        role=G(V("item"), "/role"), source=G(V("item"), "/source"), pool=List(G(V("item"), "/identity")),
        canonicalAdmission=C(False)))
    attached = Map(G(V("ordinary"), "/candidates"), L([("existing", G(V("candidate"), "/bindings")),
        ("bound", Map(forms, R(slot=Z("add", Len(V("existing")), V("index")), identity=G(V("form"), "/identity"),
            selection=At(V("sourceSelections"), V("index")), native=R(fragment=V("form"))), "form"))],
        Merge(V("candidate"), R(bindings=Concat(V("existing"), V("bound"))))), "candidate")
    return Require(Q("gt", I("/count"), C(0)), L([("predecessors", List(*(read(role) for role in PREDECESSORS)))],
        Require(valid, L([("ordinary", ordinary), ("sourceSelections", source_selections)],
            Merge(V("ordinary"), R(candidates=attached, selections=Concat(G(V("ordinary"), "/selections"), V("sourceSelections"))))),
            "Grand-Convergence-needs-four-distinct-K01-forms-of-one-identity")), "nonempty-Grand-Convergence-population")


def _compile_shared_leaf_materialization(methodology, profile_id, operations, entries):
    """Compile one exact common owned leaf operation without cloning it for
    every lexical entry. Actual source records remain independently queried
    from the signed profile. Other heterogeneous recipes use the general
    compilation below."""
    if ("writtenPolicy" in methodology or predecessor_slots(methodology) or not entries or
            any("practiceWitness" in rule for rule in keyed(methodology.get("rules", {})).values())):
        return None
    signatures={tuple(entry.get("constructionOperations",())) for entry in entries.values()}
    if len(signatures)!=1 or any(entry.get("constructionBindings") for entry in entries.values()):
        return None
    (signature,)=signatures
    if len(signature)!=1 or signature[0] not in operations:
        return None
    operation, contract=operations[signature[0]]
    if contract.get("effects") or set(contract["inputs"])!={"state"} or not {"native","receiverModified"}<=set(contract["outputs"]):
        return None
    binding,state,leaf=V("binding"),V("state"),V("leaf")
    call={"op":"native.invoke","request":R(operation=C(operation),revision=C("self"),
        inputs=R(state=Merge(state,R(selectedBindings=List(binding),conceptBinding=binding,
            fragment=G(leaf,"/fragment"),sharedContext=state))),
        seed={"op":"digest","bytes":True,"domain":"Methodology-leaf-operation-seed/v1","value":R(
            seed=G(state,"/seed"),slot=G(binding,"/slot"),leaf=G(binding,"/identity"),operation=C(operation),ordinal=C(0))})}
    result=G(V("call"),"/result/native",C(None))
    available=Q("ne",result,C(None))
    contribution=R(leaf=G(binding,"/identity"),operation=C(operation),kind=C("construct"),
        nativeResult=G(V("call"),"/result"),resultPath=C("/native"),receipt=G(V("call"),"/receipt"),
        available=available,canonicalWrite=C(False))
    constructed=L([("call",call),("contributions",List(contribution))],
        R(available=available,binding=Merge(binding,R(native=Merge(leaf,R(fragment=result)),
            materialization=V("contributions"),taxonomyUnchanged=C(True))),
            contributions=V("contributions"),unavailable=T(available,C(None),C("owned-leaf-construction-unavailable"))))
    unknown=R(available=C(False),binding=binding,contributions=C([]),unavailable=C("unknown-canonical-methodology-leaf"))
    exact=L([("leaf",At(V("entries"),G(binding,"/identity")))],
        Require(Q("eq",G(binding,"/native"),leaf),constructed,"selected-canonical-leaf-must-be-the-current-owned-entry"))
    literal=R(available=Q("ne",G(binding,"/native",C(None)),C(None)),binding=binding,
        contributions=List(R(kind=C("temporary-literal"),fragment=G(binding,"/native",C(None)),
            evidence=G(binding,"/literalEvidence",C(None)),receipt=G(binding,"/literalReceipt",C(None)),canonicalAdmission=C(False))),
        unavailable=T(Q("eq",G(binding,"/native",C(None)),C(None)),C("unresolved-temporary-literal"),C(None)))
    functions={"methodology.bind-shared":{"parameters":["binding","state","entries"],"body":
        T(Q("eq",G(binding,"/selection/kind"),C("canonical")),
            T(Q("in",G(binding,"/identity"),{"op":"keys","value":V("entries")}),exact,unknown),
            Require(Q("eq",G(binding,"/selection/kind"),C("temporary-literal")),literal,"explicit-canonical-or-temporary-concept-scope"))}}
    # The current signed taxonomy is pinned by the source revision and exact
    # declaration. One constant, not thousands of duplicate leaf closures.
    current=owned_profile_domain(profile_id,"methodology")
    rows=Map(G(I("/state"),"/selectedBindings"),Call("methodology.bind-shared",V("item"),I("/state"),G(V("current"),"/taxonomy/entries")))
    return Program(L([("current",current)],Require(
        Q("eq",G(V("current"),"/taxonomy"),C(methodology["taxonomy"])),
        L([("rows",rows)],R(state=Merge(I("/state"),R(selectedBindings=Map(V("rows"),G(V("item"),"/binding")),
            conceptMaterializations=V("rows"))),available=Q("eq",Len(Filter(V("rows"),G(V("item"),"/available"))),Len(V("rows"))),
            contributions=V("rows"),unavailable=Filter(V("rows"),{"op":"not","value":G(V("item"),"/available")}),
            taxonomyUnchanged=C(True),canonicalMutation=C(False))),"current-owned-specialist-taxonomy")),functions)


def compile_concept_materialization(methodology, profile_id, operations):
    """Bind every actual local signature; preserve returned native state.

    An existing state->native operation has an exact default binding. Other
    operators declare their native input expressions/result port in the leaf's
    ``constructionBindings``. Those declarations compile to calls, not prompts.
    ``kind: validate`` executes an actual predicate result between generators.
    All supplied signatures are reconciled against the enrolled owned contract.
    """
    entries = keyed(methodology["taxonomy"]["entries"])
    shared=_compile_shared_leaf_materialization(methodology,profile_id,operations,entries)
    if shared is not None:
        return shared
    from .knowledge_written_methodology import compile_guarded_order, guarded_leaf_orders, ordered_leaf_operations
    orders = ordered_leaf_operations(methodology, entries)
    guarded = guarded_leaf_orders(methodology, entries)
    functions = {}
    unavailable = R(available=C(False), binding=V("binding"), contributions=C([]),
        unavailable=C("unknown-canonical-methodology-leaf"))
    for leaf_ordinal, (identity, entry) in enumerate(sorted(entries.items())):
        initial = R(available=C(True), fragment=C(entry["fragment"]), contributions=C([]), unavailable=C(None))
        declared = entry.get("constructionBindings", {})
        original = entry["constructionOperations"]
        actual = orders.get(identity, original)
        seed_ordinals = {name: index for index, name in enumerate(original)} if identity in orders else {}
        step_functions = []
        for ordinal, name in enumerate(actual):
            if name not in operations:
                fail("unacquired_concept", "A selected leaf requires its actual owned construction operation", leaf=identity, operation=name)
            operation, contract = operations[name]
            if contract.get("effects"):
                fail("effectful_concept_constructor", "Temporary concept construction cannot authorize canonical or foreign state changes", leaf=identity, operation=name)
            declaration = declared.get(name)
            if declaration is None:
                if set(contract["inputs"]) != {"state"} or not {"native", "receiverModified"} <= set(contract["outputs"]):
                    fail("unbound_concept_signature", "The leaf must bind each actual native input and output of its specialist operation", leaf=identity, operation=name)
                inputs = R(state=Merge(V("state"), R(selectedBindings=List(V("binding")), conceptBinding=V("binding"),
                    fragment=G(V("prior"), "/fragment"), sharedContext=V("state"))))
                kind, result_path = "construct", "/native"
            else:
                if not isinstance(declaration, dict) or declaration.get("kind") not in ("construct", "validate"):
                    fail("unbound_concept_signature", "A specialist step needs an actual generator or validator result", leaf=identity, operation=name)
                supplied = declaration.get("inputs", {})
                if set(supplied) != set(contract["inputs"]) or any(not isinstance(value, dict) or not value.get("op") for value in supplied.values()):
                    fail("unbound_concept_signature", "A leaf's native input expressions must bind its exact declared ports", leaf=identity, operation=name)
                result_path = declaration.get("resultPath", "")
                if not result_path.startswith("/") or result_path.split("/")[1].replace("~1", "/").replace("~0", "~") not in contract["outputs"]:
                    fail("unbound_concept_signature", "The specialist result must be read from an actual output port", leaf=identity, operation=name)
                kind, inputs = declaration["kind"], R(**deepcopy(supplied))
            call = {"op": "native.invoke", "request": R(operation=C(operation), revision=C("self"), inputs=inputs,
                seed={"op": "digest", "bytes": True, "domain": "Methodology-leaf-operation-seed/v1", "value": R(
                    seed=G(V("state"), "/seed"), slot=G(V("binding"), "/slot"), leaf=C(identity), operation=C(operation),
                    ordinal=C(seed_ordinals.get(name, ordinal)))})}
            value = G(V("call"), "/result" + result_path, C(None))
            valid = Q("eq", V("value"), C(True)) if kind == "validate" else Q("ne", V("value"), C(None))
            executed = L([("fragment", G(V("prior"), "/fragment")),
                ("controls", G(V("state"), "/controls", C({}))), ("seed", G(V("state"), "/seed")),
                ("call", call), ("value", value), ("valid", valid)],
                R(available=V("valid"), fragment=G(V("prior"), "/fragment") if kind == "validate" else V("value"),
                    unavailable=T(V("valid"), C(None), C("owned-leaf-validator-rejected" if kind == "validate" else "owned-leaf-construction-unavailable")),
                    contributions=Concat(G(V("prior"), "/contributions"), List(R(leaf=C(identity), operation=C(operation), kind=C(kind),
                        nativeResult=G(V("call"), "/result"), resultPath=C(result_path), receipt=G(V("call"), "/receipt"),
                        **({"writtenStep": C(name)} if "writtenPolicy" in methodology else {}),
                        available=V("valid"), canonicalWrite=C(False))))))
            step_name = f"methodology.leaf-step/{leaf_ordinal}/{ordinal}"
            functions[step_name] = {"parameters": ["binding", "state", "prior", "leaf"], "body": executed}
            step_functions.append(step_name)
        # A long authored procedure formerly compiled to one recursively
        # nested prior=let(...) expression per step. The VM rejected valid
        # leaves at its expression-depth boundary before running any of the
        # earlier steps. Fold holds a single real intermediate state, and
        # static balanced dispatch adds log-depth irrespective of leaf length.
        # The ordinal is generated by the file, never supplied by the caller.
        def step_dispatch(start, stop):
            if start == stop:
                return V("stepState")
            if start + 1 == stop:
                return Call(step_functions[start], V("binding"), V("state"), V("stepState"), V("leaf"))
            middle = (start + stop) // 2
            return T(Q("lt", V("step"), C(middle)), step_dispatch(start, middle), step_dispatch(middle, stop))
        step_order = [("stepOrder", compile_guarded_order(actual, *guarded[identity]))] if identity in guarded else []
        procedure = V("stepOrder") if step_order else C(list(range(len(step_functions))))
        chain = Fold(procedure, initial,
            T(G(V("stepState"), "/available"), step_dispatch(0, len(step_functions)), V("stepState")),
            name="step", accumulator="stepState")
        if identity in guarded:
            chain = T(Q("eq", Len(V("stepOrder")), C(len(step_functions))), chain,
                Merge(initial, R(available=C(False), unavailable=C("written-procedure-order-conflicts-with-owned-step-dependencies"))))
        body = Require(Q("eq", G(V("binding"), "/native"), C(entry)),
            L([("leaf", G(V("binding"), "/native")), *step_order, ("materialized", chain)],
            R(available=G(V("materialized"), "/available"),
                binding=Merge(V("binding"), R(native=Merge(V("leaf"), R(fragment=G(V("materialized"), "/fragment"))),
                    materialization=G(V("materialized"), "/contributions"), taxonomyUnchanged=C(True))),
                contributions=G(V("materialized"), "/contributions"), unavailable=G(V("materialized"), "/unavailable"))),
            "selected-canonical-leaf-must-be-the-current-owned-entry")
        function = "methodology.leaf/" + identity
        functions[function] = {"parameters": ["binding", "state"], "body": body}
    # K02 must service the entire local registry. A linear if/else spine makes
    # later leaves unreachable at the VM depth limit even for a single draw.
    # Compile a balanced tree of static owned calls. Never derive a function
    # name from a caller string; preserve exact native-entry checks above.
    ordered = sorted(entries)
    def branch(start, stop):
        if start == stop:
            return unavailable
        if start + 1 == stop:
            return Call("methodology.leaf/" + ordered[start], V("binding"), V("state"))
        middle = (start + stop) // 2
        return T(Q("lt", V("ordinal"), C(middle)), branch(start, middle), branch(middle, stop))
    dispatch = L([("identity", G(V("binding"), "/identity"))],
        T(Q("in", V("identity"), C(ordered)),
            L([("ordinal", At(C({identity: i for i, identity in enumerate(ordered)}), V("identity")))],
                branch(0, len(ordered))), unavailable))
    literal = R(available=Q("ne", G(V("binding"), "/native", C(None)), C(None)), binding=V("binding"),
        contributions=List(R(kind=C("temporary-literal"), fragment=G(V("binding"), "/native", C(None)),
            evidence=G(V("binding"), "/literalEvidence", C(None)), receipt=G(V("binding"), "/literalReceipt", C(None)), canonicalAdmission=C(False))),
        unavailable=T(Q("eq", G(V("binding"), "/native", C(None)), C(None)), C("unresolved-temporary-literal"), C(None)))
    additional = Require(Q("eq", G(V("binding"), "/selection/kind"), C("temporary-literal")),
                         literal, "explicit-canonical-or-temporary-concept-scope")
    if predecessor_slots(methodology):
        form = G(V("binding"), "/native/fragment")
        prior = Require(Both(Q("in", G(form, "/role"), C(list(PREDECESSORS))),
            Q("eq", G(form, "/role"), G(V("binding"), "/selection/role")),
            Q("eq", G(form, "/identity"), G(V("binding"), "/identity")),
            Q("eq", G(form, "/source"), G(V("binding"), "/selection/source")),
            Q("gt", Len(G(form, "/features")), C(0))),
            R(available=C(True), binding=V("binding"), contributions=List(R(kind=C("character-predecessor"),
                nativeResult=form, canonicalAdmission=C(False))), unavailable=C(None)),
            "existing-character-form-required")
        additional = T(Q("eq", G(V("binding"), "/selection/kind"), C("character-predecessor")), prior, additional)
    functions["methodology.materialize-binding"] = {"parameters": ["binding", "state"], "body":
        T(Q("eq", G(V("binding"), "/selection/kind"), C("canonical")), dispatch, additional)}
    rows = Map(G(I("/state"), "/selectedBindings"), Call("methodology.materialize-binding", V("item"), I("/state")))
    current = Q("eq", G(V("current"), "/taxonomy"), C(methodology["taxonomy"]))
    if any("practiceWitness" in rule for rule in keyed(methodology.get("rules", {})).values()):
        current = Both(current, Q("eq", G(V("current"), "/rules"), C(methodology["rules"])))
    return Program(L([("current", owned_profile_domain(profile_id, "methodology"))],
        Require(current, L([("rows", rows)],
            R(state=Merge(I("/state"), R(selectedBindings=Map(V("rows"), G(V("item"), "/binding")),
                conceptMaterializations=V("rows"))), available=Q("eq", Len(Filter(V("rows"), G(V("item"), "/available"))), Len(V("rows"))),
                contributions=V("rows"), unavailable=Filter(V("rows"), {"op": "not", "value": G(V("item"), "/available")}),
                taxonomyUnchanged=C(True), canonicalMutation=C(False))), "current-owned-specialist-taxonomy")), functions)


def with_written_procedure_trace(native, materialization, leaves):
    if not leaves:
        return native
    traces = {}
    for leaf in leaves:
        rows = Filter(G(materialization, "/contributions", C([])),
            Q("eq", G(V("item"), "/binding/identity", C(None)), C(leaf)))
        traces[leaf] = L([("writtenRows", rows)],
            T(Q("eq", Len(V("writtenRows")), C(1)), L([("leaf", At(V("writtenRows"), C(0)))],
              T(Q("eq", G(V("leaf"), "/available", C(False)), C(True)),
                Map(G(V("leaf"), "/contributions", C([])), G(V("item"), "/writtenStep", C(None))), C(None))), C(None)))
    return T(Q("eq", native, C(None)), C(None), Merge(native, R(writtenProcedures=R(**traces))))


def compile_specialist_constructor(materialization, construction, *, prepared=False, written_leaves=()):
    """Compose the complete specialist call over its retained core intelligence."""
    invoke = lambda operation, inputs: {"op": "native.invoke", "request": R(operation=C(operation), revision=C("self"), inputs=inputs,
        seed={"op": "digest", "domain": "Methodology-native-call-seed/v1", "bytes": True,
            "value": R(operation=C(operation), seed=G(I("/state"), "/seed"))})}
    construct = L([("call", invoke(construction, R(state=G(V("materialized"), "/result/state"))))],
        R(native=with_written_procedure_trace(
            T(Q("eq", G(V("call"), "/result/native", C(None)), C(None)), C(None),
              Merge(G(V("call"), "/result/native"), R(conceptConstruction=R(
                  bindings=G(V("materialized"), "/result/state/selectedBindings"),
                  contributions=G(V("materialized"), "/result/contributions"), materializationReceipt=G(V("materialized"), "/receipt"),
                  constructionReceipt=G(V("call"), "/receipt"), taxonomyUnchanged=C(True))))),
            G(V("materialized"), "/result"), written_leaves),
            receiverModified=C(False), concepts=G(V("materialized"), "/result"),
            **({"preparation": G(V("call"), "/result/preparation")} if prepared else {})))
    return Program(L([("materialized", invoke(materialization, R(state=I("/state"))))],
        T(G(V("materialized"), "/result/available"), construct,
            R(native=C(None), receiverModified=C(False), concepts=G(V("materialized"), "/result"),
              **({"preparation": R(state=C("unavailable-concept-materialization"), direction=C(None))} if prepared else {})))))
