"""Owned long-document construction over retained native discourse state.

Each durable task stage produces one independently checked passage. Learned
planning and realization use an exact dependency slice; the complete narrative
graph and the literal readings of earlier passages remain the authority for
cross-boundary checks. The task journal, not a caller-supplied continuation,
authenticates restart state. These terms run in the existing native runtime.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver import object_schema
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function
from .production_native import length, integer, native_invocation, native_result
from .identification_native import filter_, all_, keys, object_, scoped_request
from .narrative_native import both, any_, negate, rows


TABLES = ("entities", "assertions", "events")


def document_limits(value):
    names = ("maximum_units", "maximum_obligations", "maximum_references", "maximum_label_bytes",
             "maximum_instruction_bytes", "maximum_document_bytes", "maximum_passage_bytes",
             "maximum_context_passages", "maximum_context_bytes")
    if not isinstance(value, dict) or set(value) != set(names):
        raise OwnedFault("unavailable_resource", "Long-document construction requires its complete owned resource profile")
    if any(type(value[name]) is not int or value[name] <= 0 for name in names):
        raise OwnedFault("invalid_resource_profile", "Long-document bounds must be positive exact integers")
    if value["maximum_passage_bytes"] > value["maximum_document_bytes"]:
        raise OwnedFault("invalid_resource_profile", "Passage extent exceeds the retained document extent")
    return dict(value)


def outline_schema(bounds):
    limits = document_limits(bounds)
    label = {"type": "string", "minLength": 1, "maxLength": limits["maximum_label_bytes"]}
    instruction = {"type": "string", "minLength": 1, "maxLength": limits["maximum_instruction_bytes"]}
    reference = object_schema({"table": {"enum": list(TABLES)}, "id": label})
    references = {"type": "array", "maxItems": limits["maximum_references"], "items": reference}
    unit = object_schema({"id": label, "parent": {"oneOf": [{"type": "null"}, label]},
        "kind": {"enum": ["chapter", "scene", "paragraph"]}, "title": label, "instruction": instruction,
        "dependsOn": {"type": "array", "maxItems": limits["maximum_units"], "items": label},
        "references": references, "requiredEvidence": references})
    obligation = object_schema({"id": label, "instruction": instruction, "openedAt": label, "dueAt": label,
        "requiredEvidence": {**references, "minItems": 1}})
    return object_schema({"units": {"type": "array", "minItems": 1, "maxItems": limits["maximum_units"], "items": unit},
        "obligations": {"type": "array", "maxItems": limits["maximum_obligations"], "items": obligation}})


def _unique(values):
    return {"op": "unique", "value": values}


def _reference(table, identity):
    return record(table=const(table), id=identity)


def _refs(table, identities):
    return map_(identities, "reference_id", _reference(table, var("reference_id")))


def _bytes(text):
    return {"op": "text.byte-length", "value": text}


def _hash(domain, value):
    return {"op": "digest", "domain": domain, "value": value}


def document_functions(bounds):
    """Pure graph-cut, literal-continuity and obligation operations.

    None of these functions claims that a semantic parser or writer is already
    acquired. They check actual model results at the established native boundary.
    """
    limits = document_limits(bounds)
    f = {}
    f["document.references"] = function(["memory"], concat(*[
        _refs(table, keys(get(var("memory"), "/" + table))) for table in TABLES]))
    ref = var("reference")
    f["document.valid-references"] = function(["memory", "references"], both(
        compare("le", length(var("references")), const(limits["maximum_references"])),
        all_(var("references"), "reference", both(
            compare("eq", {"op": "sort", "value": keys(ref)}, const(["id", "table"])),
            compare("in", get(ref, "/table"), const(list(TABLES))),
            compare("gt", _bytes(get(ref, "/id")), const(0)),
            compare("le", _bytes(get(ref, "/id")), const(limits["maximum_label_bytes"])),
            compare("in", get(ref, "/id"), keys(at(var("memory"), get(ref, "/table"))))))))
    f["document.catalog"] = function(["memory"], record(
        entities=map_(rows(get(var("memory"), "/entities")), "row", record(id=at(var("row"), const(0)),
            name=get(at(var("row"), const(1)), "/name", None), role=get(at(var("row"), const(1)), "/role", None))),
        assertions=map_(rows(get(var("memory"), "/assertions")), "row", record(id=at(var("row"), const(0)),
            entity=get(at(var("row"), const(1)), "/entity"), property=get(at(var("row"), const(1)), "/property"))),
        events=map_(rows(get(var("memory"), "/events")), "row", record(id=at(var("row"), const(0)),
            participants=get(at(var("row"), const(1)), "/participants"), purpose=get(at(var("row"), const(1)), "/purpose", None)))))
    f["document.catalog"]["body"] = merge(f["document.catalog"]["body"],
        branch(compare("eq", get(var("memory"), "/relationMemory", None), const(None)), const({}),
            record(relationalContext=record(memory=get(var("memory"), "/relationMemory"),
                reasoning=get(var("memory"), "/relationalReasoning", None),
                requirements=get(var("memory"), "/relationRequirements", [])))))
    value = var("value")
    goal=at(var("row"),const(1))
    related_goals=filter_(rows(get(var("memory"),"/goals",{})),"row",any_(
        compare("eq",get(goal,"/actor"),get(ref,"/id")),compare("eq",get(goal,"/target/entity"),get(ref,"/id"))))
    goal_neighbors={"op":"fold","value":related_goals,"itemName":"row","initial":const([]),"body":concat(var("acc"),
        _refs("entities",array(get(goal,"/actor"),get(goal,"/target/entity"))))}
    optional_event = lambda name: branch(compare("in", get(value, "/" + name, None), keys(get(var("memory"), "/events"))),
        array(_reference("events", get(value, "/" + name))), const([]))
    entity_neighbors = concat(goal_neighbors,
        branch(compare("in", get(value, "/source", None), keys(get(var("memory"), "/entities"))),
            array(_reference("entities", get(value, "/source"))), const([])),
        _refs("assertions", map_(filter_(rows(get(var("memory"), "/assertions")), "row",
            compare("eq", get(at(var("row"), const(1)), "/entity"), get(ref, "/id"))), "row", at(var("row"), const(0)))))
    assertion_neighbors = concat(array(_reference("entities", get(value, "/entity"))), optional_event("source"), optional_event("endSource"),
        _refs("entities", filter_(branch(compare("eq", get(value, "/viewpoints", None), const(None)), const([]), get(value, "/viewpoints")),
            "viewpoint", compare("in", var("viewpoint"), keys(get(var("memory"), "/entities"))))))
    temporal_neighbors = {"op": "fold", "value": var("temporal"), "itemName": "constraint", "initial": const([]),
        "body": branch(any_(compare("eq", get(var("constraint"), "/left/event"), get(ref, "/id")),
            compare("eq", get(var("constraint"), "/right/event"), get(ref, "/id"))),
            concat(var("acc"), _refs("events", array(get(var("constraint"), "/left/event"), get(var("constraint"), "/right/event")))), var("acc"))}
    event_neighbors = concat(_refs("entities", _unique(concat(get(value, "/participants"), array(get(value, "/viewpoint"))))), temporal_neighbors,
        _refs("events", get(value, "/causes")),
        _refs("assertions",map_(filter_(get(value,"/intent/reasons",[]),"reason",compare("eq",get(var("reason"),"/kind"),const("perceived-world"))),
            "reason",get(var("reason"),"/assertion"))),
        _refs("assertions", map_(filter_(rows(get(var("memory"), "/assertions")), "row", any_(
            compare("eq", get(at(var("row"), const(1)), "/source", None), get(ref, "/id")),
            compare("gt", length(filter_(get(value, "/preconditions"), "claim", both(
                compare("eq", get(var("claim"), "/entity"), get(at(var("row"), const(1)), "/entity")),
                compare("eq", get(var("claim"), "/property"), get(at(var("row"), const(1)), "/property"))))), const(0)))), "row", at(var("row"), const(0)))))
    f["document.neighbors"] = function(["memory", "reference", "temporal"], bind([
        ("valid", require(call("document.valid-references", var("memory"), array(ref)), const(True), "actual-document-dependency-reference")),
        ("value", at(at(var("memory"), get(ref, "/table")), get(ref, "/id"))),
    ], _unique(branch(compare("eq", get(ref, "/table"), const("entities")), entity_neighbors,
        branch(compare("eq", get(ref, "/table"), const("assertions")), assertion_neighbors, event_neighbors)))))
    f["document.expand"] = function(["memory", "state", "temporal"], bind([
        ("neighbors", call("document.neighbors", var("memory"), at(get(var("state"), "/frontier"), const(0)), var("temporal"))),
        ("new", filter_(var("neighbors"), "neighbor", negate(compare("in", var("neighbor"), get(var("state"), "/references"))))),
        ("references", concat(get(var("state"), "/references"), var("new"))),
        ("bound", require(compare("le", length(var("references")), const(limits["maximum_references"])), const(True), "complete-document-dependency-slice-resource-profile")),
    ], record(references=var("references"), frontier=concat(map_({"op": "range", "start": const(1), "end": length(get(var("state"), "/frontier"))},
        "frontier_index", at(get(var("state"), "/frontier"), var("frontier_index"))), var("new")))))
    pov=var("perspective")
    owner=get(pov,"/observer",None)
    belief=at(var("row"),const(1))
    f["document.perspective"] = function(["request","id","fallback"],bind([
        ("scopes",get(var("request"),"/narrativePerspectives",{})),
    ],branch(compare("in",var("id"),keys(var("scopes"))),at(var("scopes"),var("id")),var("fallback"))))
    f["document.perspective-roots"] = function(["memory","perspective"],branch(compare("eq",pov,const(None)),const([]),bind([
        ("perspective",call("perspective.scope",var("memory"),pov)),
        ("beliefs",filter_(rows(get(var("memory"),"/beliefs",{})),"row",any_(
            compare("eq",get(pov,"/mode"),const("omniscient")),compare("eq",get(belief,"/observer"),owner)))),
        ("boundary",require(compare("le",length(var("beliefs")),const(limits["maximum_references"])),const(True),
            "bounded-complete-actual-perspective-evidence")),
    ],_unique(concat(branch(compare("eq",owner,const(None)),const([]),array(_reference("entities",owner))),
        {"op":"fold","value":var("beliefs"),"itemName":"row","initial":const([]),"body":concat(var("acc"),
            _refs("entities",array(get(belief,"/observer"),get(belief,"/entity"))),array(_reference("events",get(belief,"/sourceEvent"))))})))))
    f["document.cut"] = function(["memory", "roots", "temporal"], bind([
        ("roots", _unique(var("roots"))),
        ("valid", require(call("document.valid-references", var("memory"), var("roots")), const(True), "actual-document-context-roots")),
        ("expanded", {"op": "iterate", "initial": record(references=var("roots"), frontier=var("roots")),
            "maximum": const(limits["maximum_references"]), "stateName": "slice_state", "indexName": "slice_index",
            "condition": compare("gt", length(get(var("slice_state"), "/frontier")), const(0)),
            "body": call("document.expand", var("memory"), var("slice_state"), var("temporal"))}),
        ("complete", require(get(var("expanded"), "/complete"), const(True), "complete-exact-document-dependency-cut")),
        ("references", get(var("expanded"), "/state/references")),
        ("source_memory",var("memory")),
        ("memory", record(**{table: object_(filter_(var("references"), "reference", compare("eq", get(ref, "/table"), const(table))),
            "reference", get(ref, "/id"), at(get(var("memory"), "/" + table), get(ref, "/id"))) for table in TABLES})),
        ("memory",branch(compare("in",const("beliefs"),keys(var("source_memory"))),merge(var("memory"),record(
            beliefs=object_(filter_(rows(get(var("source_memory"),"/beliefs")),"row",both(
                compare("in",get(belief,"/observer"),keys(get(var("memory"),"/entities"))),
                compare("in",get(belief,"/entity"),keys(get(var("memory"),"/entities"))),
                compare("in",get(belief,"/sourceEvent"),keys(get(var("memory"),"/events"))))),
                "row",at(var("row"),const(0)),belief))),var("memory"))),
        ("memory",branch(compare("in",const("goals"),keys(var("source_memory"))),merge(var("memory"),record(
            goals=object_(filter_(rows(get(var("source_memory"),"/goals")),"row",both(
                compare("in",get(goal,"/actor"),keys(get(var("memory"),"/entities"))),
                compare("in",get(goal,"/target/entity"),keys(get(var("memory"),"/entities"))))),
                "row",at(var("row"),const(0)),goal))),var("memory"))),
        ("memory", branch(compare("eq", get(var("source_memory"), "/relationMemory", None), const(None)), var("memory"),
            merge(var("memory"), record(relationMemory=get(var("source_memory"), "/relationMemory"),
                relationalReasoning=get(var("source_memory"), "/relationalReasoning", None),
                relationalSourcePins=get(var("source_memory"), "/relationalSourcePins", []))))),
        ("temporal", filter_(var("temporal"), "constraint", both(
            compare("in", get(var("constraint"), "/left/event"), keys(get(var("memory"), "/events"))),
            compare("in", get(var("constraint"), "/right/event"), keys(get(var("memory"), "/events")))))),
    ], record(memory=var("memory"), references=var("references"), temporal=var("temporal"), complete=const(True),
        digest=_hash("owned-document-context-cut/v1", record(memory=var("memory"), references=var("references"), temporal=var("temporal"))))))

    f["document.temporal"] = function(["previous", "proposed"], {"op": "fold", "value": var("proposed"), "itemName": "constraint", "initial": var("previous"),
        "body": bind([("existing", filter_(var("acc"), "previous_constraint", compare("eq", get(var("previous_constraint"), "/id"), get(var("constraint"), "/id"))))],
            require(all_(var("existing"), "previous_constraint", compare("eq", var("previous_constraint"), var("constraint"))),
                branch(compare("eq", length(var("existing")), const(0)), concat(var("acc"), array(var("constraint"))), var("acc")),
                "retained-cross-passage-temporal-constraint-identity"))})

    f["document.position"] = function(["units", "id"], get({"op": "fold", "value": var("units"), "itemName": "unit",
        "initial": const({"cursor": 0, "position": -1}), "body": record(cursor=integer("add", get(var("acc"), "/cursor"), const(1)),
            position=branch(compare("eq", get(var("unit"), "/id"), var("id")), get(var("acc"), "/cursor"), get(var("acc"), "/position")))}, "/position"))
    unit = var("unit")
    f["document.validate-outline"] = function(["outline", "memory"], bind([
        ("units", get(var("outline"), "/units")), ("obligations", get(var("outline"), "/obligations")),
        ("ids", map_(var("units"), "unit", get(unit, "/id"))),
        ("bounds", require(both(compare("eq", {"op": "sort", "value": keys(var("outline"))}, const(["obligations", "units"])),
            compare("gt", length(var("units")), const(0)), compare("le", length(var("units")), const(limits["maximum_units"])),
            compare("eq", length(var("ids")), length(_unique(var("ids")))),
            compare("le", length(var("obligations")), const(limits["maximum_obligations"])),
            compare("eq", length(var("obligations")), length(_unique(map_(var("obligations"), "obligation", get(var("obligation"), "/id")))))),
            const(True), "bounded-unique-document-outline")),
        ("ordered", {"op": "fold", "value": var("units"), "itemName": "unit", "initial": const([]),
            "body": require(both(
                compare("eq", {"op": "sort", "value": keys(unit)}, const(["dependsOn", "id", "instruction", "kind", "parent", "references", "requiredEvidence", "title"])),
                all_(array(get(unit, "/id"), get(unit, "/title")), "label", both(compare("gt", _bytes(var("label")), const(0)),
                    compare("le", _bytes(var("label")), const(limits["maximum_label_bytes"])))),
                compare("gt", _bytes(get(unit, "/instruction")), const(0)), compare("le", _bytes(get(unit, "/instruction")), const(limits["maximum_instruction_bytes"])),
                compare("in", get(unit, "/kind"), const(["chapter", "scene", "paragraph"])),
                any_(compare("eq", get(unit, "/parent"), const(None)), compare("in", get(unit, "/parent"), var("acc"))),
                all_(get(unit, "/dependsOn"), "dependency", compare("in", var("dependency"), var("acc"))),
                call("document.valid-references", var("memory"), get(unit, "/references")),
                call("document.valid-references", var("memory"), get(unit, "/requiredEvidence"))),
                concat(var("acc"), array(get(unit, "/id"))), "actual-topologically-ordered-document-unit")}),
        ("valid_obligations", require(all_(var("obligations"), "obligation", both(
            compare("eq", {"op": "sort", "value": keys(var("obligation"))}, const(["dueAt", "id", "instruction", "openedAt", "requiredEvidence"])),
            compare("gt", _bytes(get(var("obligation"), "/id")), const(0)), compare("le", _bytes(get(var("obligation"), "/id")), const(limits["maximum_label_bytes"])),
            compare("gt", _bytes(get(var("obligation"), "/instruction")), const(0)), compare("le", _bytes(get(var("obligation"), "/instruction")), const(limits["maximum_instruction_bytes"])),
            compare("in", get(var("obligation"), "/openedAt"), var("ids")), compare("in", get(var("obligation"), "/dueAt"), var("ids")),
            compare("le", call("document.position", var("units"), get(var("obligation"), "/openedAt")), call("document.position", var("units"), get(var("obligation"), "/dueAt"))),
            compare("gt", length(get(var("obligation"), "/requiredEvidence")), const(0)),
            call("document.valid-references", var("memory"), get(var("obligation"), "/requiredEvidence")))), const(True), "actual-document-obligation-evidence-and-deadline")),
    ], var("outline")))

    witness = var("witness")
    f["document.supported"] = function(["passage", "reference"], both(
        compare("gt", length(get(var("passage"), "/semantic/readings")), const(0)),
        all_(get(var("passage"), "/semantic/readings"), "reading", both(get(var("reading"), "/check/compatible"), get(var("reading"), "/supportedInterpretation"),
            branch(compare("eq", get(ref, "/table"), const("entities")),
                compare("gt", length(filter_(get(var("reading"), "/reading/clauses"), "clause", compare("gt", length(filter_(
                    get(var("clause"), "/mentions"), "mention", compare("eq", get(var("mention"), "/selected"), get(ref, "/id")))), const(0)))), const(0)),
                compare("gt", length(filter_(get(var("reading"), "/check/witnesses"), "witness", both(
                    compare("eq", get(witness, "/status"), const("supported")), compare("in", get(ref, "/id"), get(witness, "/support")),
                    branch(compare("eq", get(ref, "/table"), const("assertions")), compare("eq", get(witness, "/claim/kind"), const("state")),
                        compare("in", get(witness, "/claim/kind"), const(["event", "causal"])))))) ,const(0)))))))
    f["document.recheck"] = function(["passage", "memory","facts"], bind([
        ("perspective",call("perspective.scope",var("memory"),get(var("passage"),"/narrativePerspective",None))),
        ("semantic_memory",merge(var("memory"),record(narrativePerspective=var("perspective"),factualContext=var("facts"),
            writingLanguage=get(var("passage"),"/writingLanguage",None), relationRequirements=const([])))),
        ("readings", map_(get(var("passage"), "/semantic/readings"), "reading", bind([
            ("checked", call("semantic.check", get(var("passage"), "/text"), get(var("reading"), "/reading"), var("semantic_memory"), get(var("passage"), "/permissions", []))),
        ], require(get(var("checked"), "/compatible"), merge(var("reading"), record(check=var("checked"))),
            "cross-passage-causal-change-contradicts-retained-literal-text")))),
        ("ambiguity",call("semantic.material-ambiguity",get(var("passage"),"/text"),var("readings"),get(var("passage"),"/permissions",[]))),
        ("unambiguous",require(compare("eq",get(var("ambiguity"),"/distinctMeanings"),const(1)),const(True),
            "retained-passage-no-longer-has-one-supported-meaning")),
    ], merge(var("passage"), record(semantic=merge(get(var("passage"), "/semantic"), record(readings=var("readings"),ambiguity=var("ambiguity")))))))
    f["document.context-passages"] = function(["passages", "unit"], bind([
        ("selected", filter_(var("passages"), "passage", any_(compare("in", get(var("passage"), "/id"), get(unit, "/dependsOn")),
            compare("eq", get(var("passage"), "/id"), get(unit, "/parent")),
            compare("eq", get(var("passage"), "/index"), integer("sub", length(var("passages")), const(1)))))),
        ("extent", {"op": "fold", "value": var("selected"), "itemName": "passage", "initial": const(0),
            "body": integer("add", var("acc"), _bytes(get(var("passage"), "/text")))}),
    ], require(both(compare("le", length(var("selected")), const(limits["maximum_context_passages"])),
        compare("le", var("extent"), const(limits["maximum_context_bytes"]))), var("selected"), "all-required-literal-context-must-fit-without-truncation")))
    return f


def document_task_program(namespace, plan, entries, functions, passage_body):
    """Bind the actual E07 passage path to authenticated durable native tasks."""
    from .document_exports import selected_export as document_export
    limits = document_limits(plan["document_continuation"])
    if "document_outline" not in entries or not plan.get("mechanism_identity"):
        raise OwnedFault("incomplete_plan", "Long writing requires its owned outline decoder and exact task entry")
    functions = dict(functions)
    functions.update(document_functions(limits))
    from .semantic_relations_native import document_coverage_functions
    functions.update(document_coverage_functions())
    from .document_structural_native import structural_functions
    functions.update(structural_functions(namespace,plan,entries))

    def replace_inputs(value, replacement, factual=None):
        if isinstance(value, list):
            return [replace_inputs(child, replacement, factual) for child in value]
        if not isinstance(value, dict) or value.get("op") == "const":
            return value
        if value.get("op") == "input":
            return get(replacement, value["path"]) if value.get("path") else replacement
        if factual is not None and value.get("op")=="call" and value.get("name")=="writing.factual-context":
            return factual
        return {key: replace_inputs(child, replacement, factual) for key, child in value.items()}

    functions["document.realize-passage"] = function(["passage_request","captured_factual"], replace_inputs(
        passage_body,var("passage_request"),var("captured_factual")))
    raw = {"op": "input", "path": ""}
    captured = get(raw, "/request")
    defaults = plan["request_defaults"]
    normalized = {name: branch(compare("eq", get(captured, "/" + name, None), const(None)), const(default), get(captured, "/" + name)) for name, default in defaults.items()}
    functions["document.request"] = function([], merge(captured, record(**normalized)))
    request = call("document.request")
    functions["document.initialize"] = function(["request"], bind([
        ("plan_choice",require(compare("eq",get(var("request"),"/writingPlanChoice",None),const(None)),const(True),
            "a-single-passage-plan-choice-cannot-bind-an-entire-document-task")),
        ("selection",require(compare("eq",length(get(var("request"),"/revisionEditSpans",[])),const(0)),const(True),
            "long-existing-text-selection-requires-its-retained-document-source")),
        ("writing_locale",call("writing.locale",get(var("request"),"/writingLocale",None))),
        ("factual",call("writing.factual-context",get(var("request"),"/factualSources",None))),
        ("request", require(both(compare("eq", get(var("request"), "/originalText", None), const(None)),
            compare("eq", length(get(var("request"), "/nativeInputs/source", [])), const(0))), var("request"), "long-document-creation-has-no-unresolved-source-revision")),
        ("memory", call("discourse.memory", var("request"))),
        ("source", _hash("owned-long-document-source-memory/v1", var("memory"))),
        ("outline", branch(compare("eq", get(var("request"), "/documentPlan", None), const(None)), bind([
            ("decoded", get(native_invocation(namespace, entries["document_outline"], record(captured_context=record(instruction=get(var("request"), "/instruction"),writingLocale=get(var("writing_locale"),"/locale"),
                nativeCatalog=call("document.catalog", var("memory")),factualContext=var("factual"),
                protected=get(var("request"), "/protectedAssertions", [])))), "/result")),
        ], get(call("choose", var("decoded"), get(var("request"), "/seed"), get(var("request"), "/deterministic", False)), "/value")), get(var("request"), "/documentPlan"))),
        ("outline", call("document.validate-outline", var("outline"), var("memory"))),
        ("scope_ids",require(all_(keys(get(var("request"),"/narrativePerspectives",{})),"id",
            compare("in",var("id"),map_(get(var("outline"),"/units"),"unit",get(var("unit"),"/id")))),const(True),
            "authored-perspective-scopes-bind-actual-document-units")),
        ("temporal", get(var("memory"), "/temporal", [])),
        ("temporal_valid", call("narrative.temporal", get(var("memory"), "/events"), var("temporal"))),
    ], record(schema=const("asterion.document-state/1"), outline=var("outline"), sourceMemory=var("source"), memory=var("memory"),factualContext=var("factual"),
        passages=const([]), text=const(""), cursor=const(0), pending=const([]), fulfilled=const([]), temporal=var("temporal"))))

    state = var("document_state")
    unit = var("unit")
    functions["document.step"] = function(["document_state", "request"], bind([
        ("unit", at(get(state, "/outline/units"), get(state, "/cursor"))),
        ("perspective",call("document.perspective",var("request"),get(unit,"/id"),get(var("request"),"/narrativePerspective",None))),
        ("pending", concat(get(state, "/pending"), filter_(get(state, "/outline/obligations"), "obligation", compare("eq", get(var("obligation"), "/openedAt"), get(unit, "/id"))))),
        ("previous", call("document.context-passages", get(state, "/passages"), unit)),
        ("related", {"op": "fold", "value": var("previous"), "itemName": "passage", "initial": const([]),
            "body": concat(var("acc"), get(var("passage"), "/created"), get(var("passage"), "/references"))}),
        ("obligation_refs", {"op": "fold", "value": var("pending"), "itemName": "obligation", "initial": const([]),
            "body": concat(var("acc"), get(var("obligation"), "/requiredEvidence"))}),
        ("roots", _unique(concat(get(unit, "/references"), get(unit, "/requiredEvidence"), var("related"), var("obligation_refs"),
            call("document.perspective-roots",get(state,"/memory"),var("perspective")),
            _refs("assertions", get(var("request"), "/protectedAssertions", []))))),
        ("cut", call("document.cut", get(state, "/memory"), var("roots"), get(state, "/temporal"))),
        ("passage_seed", _hash("owned-long-document-passage-seed/v1", record(seed=get(var("request"), "/seed"), unit=get(unit, "/id"), source=get(state, "/sourceMemory")))),
        ("passage_request", merge(var("request"), record(nativeMemory=get(var("cut"), "/memory"), memoryHandle=const(None), originalText=const(None),
            narrativePerspective=var("perspective"),
            nativeInputs=const({}), documentPlan=const(None), seed=var("passage_seed"), instruction=get(unit, "/instruction"),
            documentContext=merge(record(instruction=get(var("request"), "/instruction"), unit=unit, pending=var("pending"),
                navigation=map_(get(state, "/outline/units"), "outline_unit", record(id=get(var("outline_unit"), "/id"), parent=get(var("outline_unit"), "/parent"),
                    kind=get(var("outline_unit"), "/kind"), title=get(var("outline_unit"), "/title"))),
                previous=map_(var("previous"), "passage", record(id=get(var("passage"), "/id"), text=get(var("passage"), "/text"))),
                dependencySlice=get(var("cut"), "/references"), temporal=get(var("cut"), "/temporal"), sourceMemory=get(state, "/sourceMemory")),
                branch(compare("gt", length(get(state, "/memory/relationRequirements", [])), const(0)),
                    record(requiredRelations=get(state, "/memory/relationRequirements")), const({})))))),
        ("generated", call("document.realize-passage", var("passage_request"),get(state,"/factualContext",{}))),
        ("passage_text", get(var("generated"), "/text")),
        ("passage_bound", require(compare("le", _bytes(var("passage_text")), const(limits["maximum_passage_bytes"])), const(True), "actual-long-document-passage-byte-extent")),
        ("temporal", call("document.temporal", get(state, "/temporal"), get(var("generated"), "/plan/temporal", []))),
        ("global", call("narrative.apply", get(state, "/memory"), merge(get(var("generated"), "/plan"), record(temporal=var("temporal"))), get(var("request"), "/protectedAssertions", []))),
        ("previous_refs", call("document.references", get(state, "/memory"))),
        ("created", filter_(call("document.references", get(var("global"), "/memory")), "reference", negate(compare("in", var("reference"), var("previous_refs"))))),
        ("separator", branch(compare("eq", get(state, "/cursor"), const(0)), const(""), const("\n\n"))),
        ("start", integer("add", length(get(state, "/text")), length(var("separator")))),
        ("passage", record(id=get(unit, "/id"), parent=get(unit, "/parent"), kind=get(unit, "/kind"), title=get(unit, "/title"), index=get(state, "/cursor"),
            narrativePerspective=var("perspective"),writingLanguage=get(var("generated"),"/writingLanguage",None),
            start=var("start"), end=integer("add", var("start"), length(var("passage_text"))), text=var("passage_text"),
            semantic=get(var("generated"), "/duplexSemantics/semantic"), permissions=get(var("generated"), "/duplexSemantics/permissions"),
            plan=get(var("generated"), "/plan"), causalTrace=record(trace=get(var("global"), "/trace"), changes=get(var("global"), "/changes"),
                impact=get(var("global"), "/impact"), temporal=get(var("global"), "/temporal"), sourceRevision=get(var("global"), "/sourceRevision"),
                candidateRevision=get(var("global"), "/candidateRevision"),settledEffects=get(var("global"),"/settledEffects")),
            references=get(var("cut"), "/references"),
            contextDigest=get(var("cut"), "/digest"), created=var("created"), seed=var("passage_seed"))),
        ("passages", map_(concat(get(state, "/passages"), array(var("passage"))), "passage", call("document.recheck",
            var("passage"),get(var("global"),"/memory"),get(state,"/factualContext",{})))),
        ("passage", at(var("passages"), get(state, "/cursor"))),
        ("evidence", require(all_(get(unit, "/requiredEvidence"), "reference", call("document.supported", var("passage"), var("reference"))), const(True), "required-passage-claims-have-literal-independent-parser-support")),
        ("fulfilled", filter_(var("pending"), "obligation", all_(get(var("obligation"), "/requiredEvidence"), "reference",
            compare("gt", length(filter_(var("passages"), "passage", both(
                compare("ge", get(var("passage"), "/index"), call("document.position", get(state, "/outline/units"), get(var("obligation"), "/openedAt"))),
                call("document.supported", var("passage"), var("reference"))))), const(0))))),
        ("pending", filter_(var("pending"), "obligation", negate(compare("in", var("obligation"), var("fulfilled"))))),
        ("due", require(all_(var("pending"), "obligation", compare("gt", call("document.position", get(state, "/outline/units"), get(var("obligation"), "/dueAt")), get(state, "/cursor"))),
            const(True), "long-range-native-obligation-remains-unfulfilled-at-its-deadline")),
        ("text", concat(get(state, "/text"), var("separator"), var("passage_text"))),
        ("extent", require(compare("le", _bytes(var("text")), const(limits["maximum_document_bytes"])), const(True), "retained-long-document-byte-resource-profile")),
    ], merge(state, record(memory=get(var("global"), "/memory"), passages=var("passages"), text=var("text"), temporal=var("temporal"),
        cursor=integer("add", get(state, "/cursor"), const(1)), pending=var("pending"), fulfilled=concat(get(state, "/fulfilled"), var("fulfilled"))))))

    context = var("taskContext")
    scope = _hash("owned-E07-authenticated-document/v1", record(request=request, entry=get(context, "/entry"), context=get(context, "/context"),
        pins=get(context, "/pins"), dependencies=get(context, "/dependencyFingerprints"), numericPolicy=get(context, "/numericPolicy")))
    first = compare("eq", get(context, "/checkpoint/stage"), const(0))
    prior = get(context, "/continuation")
    complete = compare("eq", get(var("next"), "/cursor"), length(get(var("next"), "/outline/units")))
    retained = record(text=get(var("next"), "/text"), narrativeMemory=get(var("next"), "/memory"), sourceMemory=get(var("next"), "/sourceMemory"),
        factualContext=get(var("next"),"/factualContext",{}),
        documentPlan=get(var("next"), "/outline"), passages=get(var("next"), "/passages"), temporal=get(var("next"), "/temporal"), pendingObligations=get(var("next"), "/pending"),
        fulfilledObligations=get(var("next"), "/fulfilled"), complete=complete, coordinateSystem=const("unicode-scalar"),
        structuralRevision=branch(compare("eq",get(var("next"),"/mode",None),const("structural-revision")),
            record(source=get(var("next"),"/sourceDocument/sourceHandle"),originalText=get(var("next"),"/sourceDocument/text"),
                correspondence=get(var("next"),"/correspondence",[]),protected=get(var("next"),"/protected",[]),
                pendingUnits=get(var("next"),"/dirty"),completedStages=get(var("next"),"/round")),const(None)),
        seed=get(request, "/seed"), empiricalAcceptance=const("pending"), canonicalAcceptance=const(False))
    retained = merge(retained, branch(compare("gt", length(get(var("next"), "/memory/relationRequirements", [])), const(0)),
        record(relationalCoverage=var("document_relation_coverage"), relationalCoverageComplete=complete), const({})))
    final = replace_inputs(native_result("E07", namespace, plan, payload=retained, construction=retained, encoded=var("encoded_output"),
        format_=get(var("encoded_output"), "/format"), medium="media:text"), request)
    partial = replace_inputs(native_result("E07", namespace, plan, payload=retained, construction=retained, medium="media:text"), request)
    stage = bind([
        ("scope", scope),
        ("authenticated_prior", branch(first, const(True), require(both(compare("eq", get(prior, "/schema"), const("asterion.document-continuation/1")),
            compare("eq", get(prior, "/scope"), var("scope")), compare("eq", get(prior, "/document/schema"), const("asterion.document-state/1"))),
            const(True), "authenticated-document-checkpoint-scope"))),
        ("document_state", branch(first, branch(compare("eq",get(request,"/documentSource",None),const(None)),
            call("document.initialize", request),call("structure.initialize",request)), get(prior, "/document"))),
        ("next", branch(compare("eq",get(state,"/mode",None),const("structural-revision")),call("structure.step",state,request),call("document.step", state, request))),
        ("completed_obligations", require(branch(complete, compare("eq", length(get(var("next"), "/pending")), const(0)), const(True)), const(True), "complete-document-retains-no-undischarged-obligation")),
        ("document_relation_coverage", branch(both(complete,
            compare("gt", length(get(var("next"), "/memory/relationRequirements", [])), const(0))),
            call("semantic.document-coverage", var("next")), const([]))),
        ("completed_relations", require(all_(var("document_relation_coverage"), "relation_result", get(var("relation_result"), "/materialized")),
            const(True), "actual-completed-document-must-materialize-required-relations")),
        ("result", branch(complete, bind([("encoded_output", document_export(namespace, entries, request,
            get(var("next"), "/text"), get(var("next"), "/passages")))], final), partial)),
    ], record(protocol=const("asterion.continuation/1"), status=branch(complete, const("completed"), const("yielded")),
        phase=branch(complete, const("complete-long-document-candidate"), const("retained-passage-boundary")), nativeState=var("result"),
        continuation=branch(complete, const(None), record(schema=const("asterion.document-continuation/1"), scope=var("scope"), document=var("next"))), retainedArtifacts=const([])))
    authentic = both(compare("eq", get(raw, "/protocol"), const("asterion.continuation/1")), compare("eq", get(context, "/protocol"), const("asterion.task-context/1")),
        compare("eq", get(context, "/authenticated"), const(True)), compare("eq", get(context, "/entry/mechanism"), const(plan["mechanism_identity"])),
        compare("eq", get(context, "/entry/namespace"), const(namespace)), compare("eq", get(context, "/entry/revision"), get(captured, "/revision")),
        compare("eq", get(context, "/request"), captured), compare("eq", get(context, "/context"), get(raw, "/context")),
        *[compare("eq", get(context, "/task/" + key), get(raw, "/task/" + key)) for key in ("id", "stage", "idempotenceKey")])
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions,
        "body": bind([("taskContext", {"op": "native.query", "request": const({"operation": "taskContext"})})],
            require(authentic, stage, "live-host-authenticated-writing-task"))}
