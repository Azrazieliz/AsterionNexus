"""File-owned native graph edits, interval replay and temporal closure terms."""
from __future__ import annotations

from .narrative import LOCAL_AUTHORITY, event_schema, temporal_schema
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function, schema_object
from .production_native import length, integer
from .identification_native import filter_, all_, keys, object_, bounded_array


def both(*items):
    return {"op": "and", "items": list(items)}


def any_(*items):
    return {"op": "or", "items": list(items)}


def negate(value):
    return {"op": "not", "value": value}


def rows(value):
    return {"op": "entries", "value": value}


def set_(value, key, item):
    return merge(value, {"op": "object", "entries": array(array(key, item))})


def without(value, omitted):
    return object_(filter_(rows(value), "entry", negate(compare("in", at(var("entry"), const(0)), omitted))), "entry", at(var("entry"), const(0)), at(var("entry"), const(1)))


def rational(value, *, scale=None, offset=None):
    result = {"op": "rational", "value": value}
    if scale is not None:
        result["scale"] = scale
    if offset is not None:
        result["offset"] = offset
    return result


def narrative_functions(bounds):
    from .narrative_perspective_native import perspective_functions
    from .narrative_causal_windows_native import causal_window_functions
    from .narrative_intent_native import intentional_action_functions
    f = {**perspective_functions(bounds), **causal_window_functions(), **intentional_action_functions(bounds)}
    f["narrative.local"] = function(["table", "value"], both(
        compare("eq", get(var("value"), "/authority", None), const(LOCAL_AUTHORITY)),
        branch(compare("eq", var("table"), const("assertions")), compare("eq", get(var("value"), "/status", None), const("inferred")), const(True))))
    f["narrative.active"] = function(["fact", "time"], both(
        compare("le", rational(get(var("fact"), "/start", 0)), rational(var("time"))),
        branch(compare("eq", get(var("fact"), "/end", None), const(None)), const(True), compare("gt", rational(get(var("fact"), "/end")), rational(var("time"))))))
    f["narrative.schema"] = function(["memory"], bind([
        ("event_schema",branch(compare("gt",length(keys(get(var("memory"),"/goals",{}))),const(0)),
            const(event_schema(bounds,with_intent=True)),const(event_schema(bounds)))),
        ("entity_schema", schema_object({
            "id": const({"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}),
            "name": const({"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}),
            "role": const({"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}),
            "source": branch(compare("eq", length(keys(get(var("memory"), "/entities"))), const(0)), const({"type": "null"}),
                record(oneOf=array(const({"type": "null"}), record(enum=keys(get(var("memory"), "/entities"))))))})),
        ("replacements", record(entities=var("entity_schema"), events=var("event_schema"), assertions=const({
            "type": "object", "additionalProperties": False, "required": ["entity", "property", "value", "start", "end"],
            "properties": {"entity": {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]},
                "property": {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]},
                "value": {"oneOf": [{"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}, {"type": "number", "maxDigits": 20}, {"type": "boolean"}, {"type": "null"}]},
                "start": {"type": "number", "minimum": 0, "maxDigits": 20},
                "end": {"oneOf": [{"type": "null"}, {"type": "number", "minimum": 0, "maxDigits": 20}]}}}))),
        ("alternatives", {"op": "fold", "value": const(["entities", "assertions", "events"]), "itemName": "table", "initial": const([]),
            "body": concat(var("acc"), map_(filter_(rows(at(var("memory"), var("table"))), "row", both(
                call("narrative.local", var("table"), at(var("row"), const(1))),
                negate(both(compare("eq", var("table"), const("assertions")), compare("in", get(at(var("row"), const(1)), "/source", None), keys(get(var("memory"), "/events"))))))), "row", bind([
                ("replacement", at(var("replacements"), var("table"))),
                ("replacement", branch(compare("eq", var("table"), const("assertions")), var("replacement"), merge(var("replacement"), record(properties=set_(get(var("replacement"), "/properties"), const("id"), record(const=at(var("row"), const(0)))))))),
            ], schema_object({"table": record(const=var("table")), "id": record(const=at(var("row"), const(0))),
                "before": record(const=at(var("row"), const(1))), "after": record(oneOf=array(const({"type": "null"}), var("replacement")))}))))}),
    ], schema_object({"entities": bounded_array(var("entity_schema"), const(bounds["maximum_entities"])),
        "events": bounded_array(var("event_schema"), const(bounds["maximum_events"])),
        "structure": const({"type": "array", "maxItems": bounds["maximum_events"], "items": {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}}),
        "changes": record(type=const("array"), maxItems=branch(compare("eq", length(var("alternatives")), const(0)), const(0), const(sum(bounds[key] for key in ("maximum_entities", "maximum_events", "maximum_claims")))),
            items=branch(compare("eq", length(var("alternatives")), const(0)), const({"type": "null"}), record(oneOf=var("alternatives")))),
        "temporal": const(temporal_schema(bounds))})))
    f["narrative.mutate"] = function(["state", "change", "protected", "old"], bind([
        ("table", get(var("change"), "/table")), ("id", get(var("change"), "/id")),
        ("pair", array(var("table"), var("id"))), ("memory", get(var("state"), "/memory")),
        ("valid", require(both(compare("in", var("table"), const(["entities", "assertions", "events"])),
            negate(compare("in", var("pair"), get(var("state"), "/touched"))), compare("in", var("id"), keys(at(var("memory"), var("table"))))), const(True), "actual-unique-narrative-mutation")),
        ("before", at(at(var("memory"), var("table")), var("id"))), ("after", get(var("change"), "/after")),
        ("authority", require(both(compare("eq", var("before"), get(var("change"), "/before")), call("narrative.local", var("table"), var("before")),
            negate(compare("in", var("id"), var("protected"))),
            negate(both(compare("eq", var("table"), const("assertions")), compare("in", get(var("before"), "/source", None), keys(get(var("old"), "/events")))))), const(True), "source-guarded-original-narrative-authority")),
        ("after", branch(compare("eq", var("after"), const(None)), const(None), require(branch(compare("eq", var("table"), const("assertions")), const(True), compare("eq", get(var("after"), "/id"), var("id"))),
            merge(var("after"), record(authority=const(LOCAL_AUTHORITY)), branch(compare("eq", var("table"), const("assertions")), record(status=const("inferred")), const({})),
                branch(compare("in",const("viewpoints"),keys(var("before"))),record(viewpoints=get(var("before"),"/viewpoints")),const({}))),
            "stable-native-narrative-identity"))),
        ("changed", branch(compare("eq", var("after"), const(None)), without(at(var("memory"), var("table")), array(var("id"))), set_(at(var("memory"), var("table")), var("id"), var("after")))),
    ], record(memory=set_(var("memory"), var("table"), var("changed")), touched=concat(get(var("state"), "/touched"), array(var("pair"))),
        changes=concat(get(var("state"), "/changes"), array(record(table=var("table"), id=var("id"), before=var("before"), after=var("after")))),
        impact=concat(get(var("state"), "/impact"), array(var("id"))))))
    f["narrative.add"] = function(["state", "table", "item"], bind([
        ("id", get(var("item"), "/id")), ("memory", get(var("state"), "/memory")),
        ("actual", require(negate(compare("in", var("id"), keys(at(var("memory"), var("table"))))), merge(var("item"), record(authority=const(LOCAL_AUTHORITY))), "new-native-narrative-identity")),
    ], merge(var("state"), record(memory=set_(var("memory"), var("table"), set_(at(var("memory"), var("table")), var("id"), var("actual"))),
        changes=concat(get(var("state"), "/changes"), array(record(table=var("table"), id=var("id"), before=const(None), after=var("actual")))),
        impact=concat(get(var("state"), "/impact"), array(var("id")))))))
    f["narrative.base"] = function(["memory", "event_ids", "protected"], object_(filter_(rows(get(var("memory"), "/assertions")), "row", bind([
        ("id", at(var("row"), const(0))), ("fact", at(var("row"), const(1))),
        ("valid", require(both(compare("in", get(var("fact"), "/entity"), keys(get(var("memory"), "/entities"))),
            compare("in", get(var("fact"), "/status"), const(["accepted", "observed", "inferred", "unknown", "conflict"]))), const(True), "actual-native-fact-subject-status")),
    ], any_(compare("in", var("id"), var("protected")), negate(both(compare("in", get(var("fact"), "/source", None), var("event_ids")), compare("eq", get(var("fact"), "/authority", None), const(LOCAL_AUTHORITY))))))),
        "row", at(var("row"), const(0)), bind([("fact", at(var("row"), const(1)))], branch(compare("in", get(var("fact"), "/endSource", None), var("event_ids")),
            require(compare("in", const("priorEnd"), keys(var("fact"))), merge(without(var("fact"), const(["priorEnd", "endSource"])), record(end=get(var("fact"), "/priorEnd"))), "actual-original-interval-for-replay"), var("fact")))))
    f["narrative.support"] = function(["requirement", "assertions", "time"], bind([
        ("known", filter_(rows(var("assertions")), "row", both(call("narrative.active", at(var("row"), const(1)), var("time")),
            compare("eq", get(at(var("row"), const(1)), "/entity"), get(var("requirement"), "/entity")),
            compare("eq", get(at(var("row"), const(1)), "/property"), get(var("requirement"), "/property"))))),
        ("supports", filter_(var("known"), "row", both(compare("in", get(at(var("row"), const(1)), "/status"), const(["accepted", "observed", "inferred"])),
            call("narrative.claim-match",at(var("row"),const(1)),var("requirement"))))),
        ("conflicts", filter_(var("known"), "row", any_(compare("eq",get(at(var("row"),const(1)),"/status"),const("conflict")),
            both(compare("in",get(at(var("row"),const(1)),"/status"),const(["accepted","observed","inferred"])),
                call("narrative.claim-opposed",at(var("row"),const(1)),var("requirement")))))),
    ], require(both(compare("gt", length(var("supports")), const(0)), compare("eq", length(var("conflicts")), const(0))),
        record(requirement=var("requirement"), assertions=map_(var("supports"), "row", at(var("row"), const(0)))), "unthreatened-native-event-precondition")))
    f["narrative.effect"] = function(["assertions", "effect", "event", "complete", "protected", "entities"], bind([
        ("id", get(var("effect"), "/id")),
        ("actual", require(compare("in", get(var("effect"), "/entity"), keys(var("entities"))), const(True), "actual-effect-subject")),
        ("revised", object_(rows(var("assertions")), "row", at(var("row"), const(0)), bind([
            ("old", at(var("row"), const(1))),
            ("changes", both(compare("eq", get(var("old"), "/entity"), get(var("effect"), "/entity")), compare("eq", get(var("old"), "/property"), get(var("effect"), "/property")),
                call("narrative.claim-opposed",var("old"),var("effect")), call("narrative.active", var("old"), get(var("event"), "/time")))),
        ], branch(var("changes"), require(both(negate(compare("in", at(var("row"), const(0)), var("protected"))), call("narrative.local", const("assertions"), var("old")),
                negate(both(compare("eq", rational(get(var("old"), "/start", 0)), rational(get(var("event"), "/time"))), compare("in", get(var("old"), "/source", None), var("complete"))))),
            merge(var("old"), record(priorEnd=get(var("old"), "/end", None), end=get(var("event"), "/time"), endSource=get(var("event"), "/id"))), "independent-canon-protected-and-simultaneous-effects"), var("old"))))),
    ], set_(var("revised"), var("id"), merge(var("effect"), record(status=const("inferred"), source=get(var("event"), "/id"), start=get(var("event"), "/time"), end=const(None), authority=const(LOCAL_AUTHORITY)),
        branch(compare("in",const("viewpoints"),keys(var("event"))),record(viewpoints=get(var("event"),"/viewpoints")),const({}))))))
    f["narrative.event"] = function(["state", "id", "memory", "protected", "goals"], bind([
        ("event", at(get(var("memory"), "/events"), var("id"))),
        ("completed_causes",get(var("event"),"/completedCauses",[])),
        ("valid", require(both(compare("ge", rational(get(var("event"), "/time")), const(0)), compare("ge", rational(get(var("event"), "/duration")), const(0)),
            compare("in", get(var("event"), "/viewpoint"), keys(get(var("memory"), "/entities"))),
            all_(get(var("event"), "/participants"), "entity", compare("in", var("entity"), keys(get(var("memory"), "/entities")))),
            all_(get(var("event"), "/causes"), "cause", compare("le", rational(get(at(get(var("memory"), "/events"), var("cause")), "/time")), rational(get(var("event"), "/time")))),
            compare("eq",length(var("completed_causes")),length({"op":"unique","value":var("completed_causes")})),
            all_(var("completed_causes"),"cause",branch(compare("in",var("cause"),get(var("event"),"/causes")),bind([
                ("actual",at(get(var("memory"),"/events"),var("cause"))),
            ],compare("le",rational(get(var("actual"),"/time"),offset=get(var("actual"),"/duration")),rational(get(var("event"),"/time")))),const(False))),
            all_(get(var("event"),"/preconditions"),"requirement",both(
                compare("in",get(var("requirement"),"/holds","at-start"),const(["at-start","through-end"])),
                compare("in",get(var("requirement"),"/polarity","positive"),const(["positive","negative"])))),
            all_(get(var("event"),"/effects"),"effect",both(
                compare("in",get(var("effect"),"/polarity","positive"),const(["positive","negative"])),
                compare("in",get(var("effect"),"/at","start"),const(["start","completion"])))),
            all_(get(var("event"), "/effects"), "left", all_(get(var("event"), "/effects"), "right", branch(both(
                compare("eq", get(var("left"), "/entity"), get(var("right"), "/entity")), compare("eq", get(var("left"), "/property"), get(var("right"), "/property")),
                any_(compare("eq",get(var("left"),"/at","start"),get(var("right"),"/at","start")),
                    compare("eq",rational(get(var("event"),"/duration")),const(0)))),
                negate(call("narrative.claim-opposed",var("left"),var("right"))), const(True))))), const(True), "native-causality-subject-and-effect-consistency")),
        ("supports", map_(get(var("event"), "/preconditions"), "claim", call("narrative.support", var("claim"), get(var("state"), "/assertions"), get(var("event"), "/time")))),
        ("intent",call("narrative.intentional-action",var("event"),merge(var("memory"),record(assertions=get(var("state"),"/assertions"))),var("goals"))),
        ("start_effects",filter_(get(var("event"),"/effects"),"effect",compare("eq",get(var("effect"),"/at","start"),const("start")))),
        ("completion_effects",filter_(get(var("event"),"/effects"),"effect",compare("eq",get(var("effect"),"/at","start"),const("completion")))),
        ("assertions", {"op": "fold", "value": var("start_effects"), "itemName": "effect", "initial": get(var("state"), "/assertions"),
            "body": call("narrative.effect", var("acc"), var("effect"), var("event"), get(var("state"), "/complete"), var("protected"), get(var("memory"), "/entities"))}),
    ], record(assertions=var("assertions"), complete=concat(get(var("state"), "/complete"), array(var("id"))),
        pending=filter_(get(var("state"), "/pending"), "pending", compare("ne", var("pending"), var("id"))),
        settledEffects=get(var("state"),"/settledEffects"),
        pendingEffects=branch(compare("eq",length(var("completion_effects")),const(0)),get(var("state"),"/pendingEffects"),
            concat(get(var("state"),"/pendingEffects"),array(record(event=var("id"),effects=var("completion_effects"),
                time=rational(get(var("event"),"/time"),offset=get(var("event"),"/duration")))))),
        trace=concat(get(var("state"), "/trace"), array(record(event=var("id"), causes=get(var("event"), "/causes"),
            supports=var("supports"), effects=get(var("event"), "/effects"),intent=var("intent")))))))
    f["narrative.settle-effects"] = function(["state","memory","protected","settlement"],bind([
        ("event",merge(at(get(var("memory"),"/events"),get(var("settlement"),"/event")),record(time=get(var("settlement"),"/time")))),
        ("assertions",{"op":"fold","value":get(var("settlement"),"/effects"),"itemName":"effect","initial":get(var("state"),"/assertions"),
            "body":call("narrative.effect",var("acc"),var("effect"),var("event"),get(var("state"),"/complete"),var("protected"),get(var("memory"),"/entities"))}),
    ],merge(var("state"),record(assertions=var("assertions"),pendingEffects=filter_(get(var("state"),"/pendingEffects"),"entry",
        compare("ne",get(var("entry"),"/event"),get(var("settlement"),"/event"))),
        settledEffects=concat(get(var("state"),"/settledEffects"),array(record(event=get(var("settlement"),"/event"),time=get(var("settlement"),"/time"),
            assertions=map_(get(var("settlement"),"/effects"),"effect",get(var("effect"),"/id")))))))))
    f["narrative.next"] = function(["state", "memory", "protected", "goals"], branch(both(
        compare("eq",length(get(var("state"),"/pending")),const(0)),compare("eq",length(get(var("state"),"/pendingEffects")),const(0))), var("state"), bind([
        ("ready", filter_(get(var("state"), "/pending"), "id", all_(get(at(get(var("memory"), "/events"), var("id")), "/causes"), "cause", compare("in", var("cause"), get(var("state"), "/complete"))))),
        ("id",branch(compare("eq",length(var("ready")),const(0)),const(None),{"op": "fold", "value": var("ready"), "itemName": "id", "initial": at(var("ready"), const(0)),
            "body": branch(compare("lt", rational(get(at(get(var("memory"), "/events"), var("id")), "/time")), rational(get(at(get(var("memory"), "/events"), var("acc")), "/time"))), var("id"), var("acc"))})),
        ("settlement",{"op":"fold","value":get(var("state"),"/pendingEffects"),"itemName":"entry","initial":const(None),
            "body":branch(compare("eq",var("acc"),const(None)),var("entry"),branch(compare("lt",get(var("entry"),"/time"),get(var("acc"),"/time")),
                var("entry"),var("acc")))}),
        ("first",branch(compare("eq",var("settlement"),const(None)),const(False),
            branch(compare("eq",var("id"),const(None)),const(True),
                compare("le",get(var("settlement"),"/time"),rational(get(at(get(var("memory"),"/events"),var("id")),"/time")))))),
    ],branch(var("first"),call("narrative.settle-effects",var("state"),var("memory"),var("protected"),var("settlement")),
        require(compare("ne",var("id"),const(None)),call("narrative.event",var("state"),var("id"),var("memory"),var("protected"),var("goals")),
            "complete-acyclic-native-causal-support")))))
    f.update(temporal_functions())
    relevant_assertions = filter_(get(var("support"), "/assertions"), "assertion", compare("in", var("assertion"), var("impact")))
    relevant_support = filter_(get(var("trace"), "/supports"), "support", compare("gt", length(relevant_assertions), const(0)))
    relevant_trace = filter_(var("trace"), "trace", both(compare("eq", get(var("trace"), "/event"), var("id")), compare("gt", length(relevant_support), const(0))))
    dependencies = concat(get(at(get(var("memory"), "/events"), var("id")), "/causes"), get(at(get(var("memory"), "/events"), var("id")), "/participants"))
    relevant_dependencies = filter_(dependencies, "dependency", compare("in", var("dependency"), var("impact")))
    f["narrative.depends"] = function(["id", "memory", "trace", "impact"], any_(compare("gt", length(relevant_dependencies), const(0)), compare("gt", length(relevant_trace), const(0))))
    affected_events = filter_(keys(get(var("memory"), "/events")), "id", call("narrative.depends", var("id"), var("memory"), var("trace"), var("impact")))
    affected_facts = filter_(rows(get(var("memory"), "/assertions")), "row", compare("in", get(at(var("row"), const(1)), "/source", None), var("impact")))
    f["narrative.impact-step"] = function(["memory", "trace", "impact"], {"op": "unique", "value": concat(var("impact"), affected_events, map_(affected_facts, "row", at(var("row"), const(0))))})
    f["narrative.apply"] = function(["old", "plan", "protected"], bind([
        ("old", merge(record(entities=get(var("old"), "/entities"), assertions=get(var("old"), "/assertions"), events=get(var("old"), "/events")),
            branch(compare("in",const("beliefs"),keys(var("old"))),record(beliefs=get(var("old"),"/beliefs")),const({})),
            branch(compare("in",const("goals"),keys(var("old"))),record(goals=get(var("old"),"/goals")),const({})))),
        ("protected_valid", require(all_(var("protected"), "id", compare("in", var("id"), keys(get(var("old"), "/assertions")))), const(True), "actual-protected-narrative-scope")),
        ("state", {"op": "fold", "value": get(var("plan"), "/changes", []), "itemName": "change", "initial": record(memory=var("old"), touched=const([]), changes=const([]), impact=const([])),
            "body": call("narrative.mutate", var("acc"), var("change"), var("protected"), var("old"))}),
        ("state", {"op": "fold", "value": const(["entities", "events"]), "itemName": "table", "initial": var("state"),
            "body": {"op": "fold", "value": at(var("plan"), var("table")), "itemName": "item", "initial": var("acc"), "body": call("narrative.add", var("acc"), var("table"), var("item"))}}),
        ("memory", get(var("state"), "/memory")), ("events", get(var("memory"), "/events")),
        ("belief_evidence",call("perspective.belief-sources",var("memory"))),
        ("goals",call("narrative.goal-store",var("memory"))),
        ("pending", filter_(keys(var("events")), "id", call("narrative.local", const("events"), at(var("events"), var("id"))))),
        ("effects", {"op": "fold", "value": var("pending"), "itemName": "id", "initial": const([]), "body": concat(var("acc"), map_(get(at(var("events"), var("id")), "/effects"), "effect", record(id=get(var("effect"), "/id"), event=var("id"))))}),
        ("effects_valid", require(both(compare("eq", length(var("effects")), length({"op": "unique", "value": map_(var("effects"), "effect", get(var("effect"), "/id"))})),
            all_(var("effects"), "effect", branch(compare("in", get(var("effect"), "/id"), keys(get(var("memory"), "/assertions"))), bind([
                ("existing", at(get(var("memory"), "/assertions"), get(var("effect"), "/id"))),
            ], both(call("narrative.local", const("assertions"), var("existing")), compare("eq", get(var("existing"), "/source", None), get(var("effect"), "/event")))), const(True)))), const(True), "stable-independent-event-effect-identities")),
        ("base", call("narrative.base", var("memory"), {"op": "unique", "value": concat(keys(get(var("old"), "/events")), keys(var("events")))}, var("protected"))),
        ("replayed", {"op": "fold", "value": concat(var("pending"),var("pending")), "itemName": "iteration",
            "initial": record(assertions=var("base"),pending=var("pending"),complete=filter_(keys(var("events")), "id", negate(compare("in", var("id"), var("pending")))),
                trace=const([]),pendingEffects=const([]),settledEffects=const([])),
            "body": call("narrative.next", var("acc"), var("memory"), var("protected"),var("goals"))}),
        ("replay_complete",require(both(compare("eq",length(get(var("replayed"),"/pending")),const(0)),
            compare("eq",length(get(var("replayed"),"/pendingEffects")),const(0))),const(True),"complete-actual-start-and-completion-effects")),
        ("memory", merge(var("memory"), record(assertions=get(var("replayed"), "/assertions")))),
        ("trace",call("narrative.window-witnesses",get(var("replayed"),"/trace"),var("events"),get(var("memory"),"/assertions"))),
        ("continuous_support",require(all_(var("trace"),"step",all_(get(var("step"),"/windows"),"window",get(var("window"),"/valid"))),
            const(True),"retained-causal-span-threat-or-uncovered-time-window")),
        ("trace",map_(var("trace"),"step",branch(compare("eq",get(var("step"),"/intent",None),const(None)),var("step"),
            merge(var("step"),record(intentOutcome=call("narrative.intent-outcome",at(var("events"),get(var("step"),"/event")),
                get(var("step"),"/intent"),var("memory"),var("goals"))))))),
        ("protected_unchanged", require(all_(var("protected"), "id", branch(compare("in", var("id"), keys(get(var("memory"), "/assertions"))), compare("eq", at(get(var("old"), "/assertions"), var("id")), at(get(var("memory"), "/assertions"), var("id"))), const(False))), const(True), "unchanged-protected-narrative-closure")),
        ("temporal", call("narrative.temporal", var("events"), get(var("plan"), "/temporal", []))),
        ("impact", {"op": "fold", "value": {"op": "range", "start": const(0), "end": integer("add", integer("add", length(keys(var("events"))), length(keys(get(var("memory"), "/assertions")))), integer("add", length(keys(get(var("memory"), "/entities"))), const(1)))}, "itemName": "iteration", "initial": get(var("state"), "/impact"),
            "body": call("narrative.impact-step", var("memory"), var("trace"), var("acc"))}),
    ], record(memory=var("memory"), trace=var("trace"), changes=get(var("state"), "/changes"), impact=var("impact"), temporal=var("temporal"),
        sourceRevision={"op": "digest", "domain": "owned-narrative-memory", "value": var("old")},
        candidateRevision={"op": "digest", "domain": "owned-narrative-memory", "value": var("memory")}, canonicalWrite=const(False),
        effectClock=const("exact-event-start-or-completion"),settledEffects=get(var("replayed"),"/settledEffects"),authority=const(LOCAL_AUTHORITY))))
    return f


def temporal_functions():
    f = {}
    f["narrative.point"] = function(["event", "point"], {"op": "digest", "domain": "owned-temporal-point", "value": record(event=var("event"), point=var("point"))})
    f["narrative.relax"] = function(["state", "edge"], bind([
        ("from", get(var("edge"), "/from")), ("to", get(var("edge"), "/to")),
        ("distance", rational(at(get(var("state"), "/distances"), var("from")), offset=get(var("edge"), "/upper"))),
    ], branch(compare("lt", var("distance"), at(get(var("state"), "/distances"), var("to"))),
        record(distances=set_(get(var("state"), "/distances"), var("to"), var("distance")), changed=const(True), witness=var("edge")), var("state"))))
    f["narrative.temporal"] = function(["events", "constraints"], bind([
        ("points", concat(array(record(id=const("origin"), event=const(None), point=const("origin"), time=rational(const(0)))),
            {"op": "fold", "value": keys(var("events")), "itemName": "id", "initial": const([]), "body": concat(var("acc"), map_(const(["start", "end"]), "point", bind([
                ("event", at(var("events"), var("id"))),
            ], record(id=call("narrative.point", var("id"), var("point")), event=var("id"), point=var("point"), time=rational(get(var("event"), "/time"), offset=branch(compare("eq", var("point"), const("end")), get(var("event"), "/duration"), const(0)))))))})),
        ("point_ids", map_(var("points"), "point", get(var("point"), "/id"))),
        ("edges", concat({"op": "fold", "value": filter_(var("points"), "point", compare("ne", get(var("point"), "/id"), const("origin"))), "itemName": "point", "initial": const([]),
            "body": concat(var("acc"), array(record(**{"from": const("origin"), "to": get(var("point"), "/id"), "upper": get(var("point"), "/time"), "witness": var("point")}),
                record(**{"from": get(var("point"), "/id"), "to": const("origin"), "upper": rational(get(var("point"), "/time"), scale=const(-1)), "witness": var("point")})))},
            map_(var("constraints"), "constraint", bind([
                ("left", call("narrative.point", get(var("constraint"), "/left/event"), get(var("constraint"), "/left/point"))),
                ("right", call("narrative.point", get(var("constraint"), "/right/event"), get(var("constraint"), "/right/point"))),
            ], require(both(compare("in", var("left"), var("point_ids")), compare("in", var("right"), var("point_ids"))), record(**{
                "from": var("right"), "to": var("left"), "upper": rational(get(var("constraint"), "/upper")), "witness": var("constraint")}), "actual-temporal-endpoint-authority"))))),
        ("closure", {"op": "fold", "value": var("point_ids"), "itemName": "iteration", "initial": record(distances=object_(var("point_ids"), "id", var("id"), rational(const(0))), changed=const(True), witness=const(None)),
            "body": branch(get(var("acc"), "/changed"), {"op": "fold", "value": var("edges"), "itemName": "edge", "initial": merge(var("acc"), record(changed=const(False))), "body": call("narrative.relax", var("acc"), var("edge"))}, var("acc"))}),
    ], require(negate(get(var("closure"), "/changed")), record(algorithm=const("exact-rational-bellman-ford"), constraints=var("constraints"),
        points=map_(filter_(var("points"), "point", compare("ne", get(var("point"), "/id"), const("origin"))), "point", without(var("point"), const(["id"]))), feasible=const(True)), "exact-native-temporal-negative-cycle")))
    return f
