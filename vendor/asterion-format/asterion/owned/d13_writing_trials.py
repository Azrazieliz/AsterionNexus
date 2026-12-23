"""Independent D13 clock and conventional document observation.

The retained native plan provides event identities and times, not its own
verdict. The sealed reviewer allocation names the actual story roles. The
native search journal can also establish an actually rejected bridge proposal.
Reading the export checks the literal result, not whether its narration is licensed;
the latter still needs the separate semantic instrument.
"""
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
import re
from uuid import UUID

from .contracts import OwnedFault, digest
from .conformance import reserved
from .g11_clean_writing import independently_observe_text
from .native_evaluation import observed_fingerprint


REQUEST = "d13WritingRoute"
TRUTH = "D13IndependentWriting"
POLICY = "D13TechnicalPolicy"
NARRATION = "D13IndependentNarration"
REREAD = "d13-independent-reread"
CONTRAST = "d13-independent-before"
BEFORE = "Mara folded the map before Ivo saw the ferry mark."
GATES = {key: "G09/D13/" + key for key in (
    "chronology", "source_grounding", "viewpoint", "disclosure", "incremental_contradictions")}
WORKED = {"semantic_event_graph": "chronology", "causal_preconditions": "source_grounding",
          "scoped_beliefs": "viewpoint", "licensed_narration": "disclosure",
          "incremental_repair": "incremental_contradictions", "decoded_document": "chronology"}
OUTPUT = "d13-independent-native-document"
SCHEMA = "asterion.d13-independent-writing-observation/1"
MIME = {"txt": "text/plain", "markdown": "text/markdown",
        "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document"}
ROLES = ("closure", "clue", "approach", "ferry", "retrieval")
PLANNING_CONTEXT = ("instruction","nativeInputs","originalText","memoryPointer","narrativePerspective",
                    "writingLocale","protectedAssertions","protectedSpans","revisionEditSpans",
                    "documentContext","factualSources")


def _fail(message):
    raise OwnedFault("invalid_d13_writing", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _owner(value):
    try:
        return str(UUID(value)) == value
    except (ValueError, TypeError, AttributeError):
        return False


def _reader_step(route, production, reader, step):
    inputs = production["inputs"]
    result = {"observedStep": route["step"]}
    call = {"method": "nativeInvoke", "operation": reader["operation"], "revision": reader["revision"],
            "inputs": {"originalText": BEFORE if step == CONTRAST else
                       {**result, "pointer": "/result/objects/0/payload/text"},
                       "nativeMemory": {**result, "pointer": "/result/objects/1/payload/narrativeMemory"},
                       "narrativePerspective": deepcopy(inputs["narrativePerspective"]),
                       "writingLocale": inputs.get("writingLocale"), "memoryHandle": None,
                       "memoryPointer": "/payload/data/narrative", "nativeInputs": {},
                       "permittedAmbiguities": [], "interpretationFocus": "", "factualSources": None}}
    return {"file": reader["file"], "id": step, "request": call}


def compile_route(*, route, enrolled, production, changed, reader, narration, export_policy, max_input_bytes):
    """Compile a fresh Writer, changed-clue study and separate protected E07 reader."""
    from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
    from .independent_metrics import compile_instrument
    if (not isinstance(route, dict) or route.get("format") not in MIME or not _token(route.get("changedStep"))
            or not isinstance(enrolled, dict) or "attemptEvent" not in enrolled.get("bridge", {})
            or not {"flashback", "focalization", "changedClue"} <= set(enrolled)
            or "availability" not in enrolled["changedClue"] or not isinstance(production, dict)
            or not isinstance(production.get("inputs"), dict) or not isinstance(changed, dict)):
        _fail("D13 technical work needs the actual bridge attempt, perspective, flashback and later ferry authority")
    if (not isinstance(reader, dict) or set(reader) != {"file", "namespace", "revision", "mechanism", "operation"}
            or not _token(reader["file"]) or reader["file"] == route["producer"]
            or not _owner(reader["namespace"]) or reader["namespace"] == enrolled["namespace"]
            or not _pin(reader["revision"]) or not _token(reader["mechanism"])
            or not _token(reader["operation"]) or not re.fullmatch(r"interpret/retained-reading/[A-Za-z0-9_.-]{1,160}", reader["operation"])
            or len({route["step"], route["changedStep"], REREAD, CONTRAST}) != 4):
        _fail("D13 requires a separate independently pinned read-only Writer")
    cap = enrolled["focalization"]["maximumClaims"]
    if (not isinstance(narration, dict) or set(narration) != {"producerNamespace", "requiredCommitments", "forbiddenCommitments"}
            or narration["producerNamespace"] != enrolled["namespace"]
            or not all(isinstance(narration[key], list) and narration[key] for key in ("requiredCommitments", "forbiddenCommitments"))
            or len(narration["requiredCommitments"]) + len(narration["forbiddenCommitments"]) > cap):
        _fail("D13 requires bounded independently held positive and excluded narrated commitments")
    for rows in (narration["requiredCommitments"], narration["forbiddenCommitments"]):
        if not all(isinstance(row, dict) and set(row) == {"claim", "commitment", "speaker"}
                   and row["commitment"] == "asserted" and row["speaker"] is None
                   and isinstance(row["claim"], dict) and row["claim"].get("polarity") == "positive"
                   and row["claim"].get("kind") in {"event", "state", "belief", "causal"} for row in rows):
            _fail("D13 held-out commitments must name actual typed narrator assertions")
    if (not any(row["claim"]["kind"] == "event" and row["claim"].get("participants")
                for row in narration["requiredCommitments"])
            or not any(row["claim"]["kind"] in {"state", "event"} for row in narration["forbiddenCommitments"])
            or any(row in narration["forbiddenCommitments"] for row in narration["requiredCommitments"])):
        _fail("D13 must admit the intended act and independently exclude the unsupported sight implication")
    steps = [{"id": route["step"], "file": route["producer"], "request": deepcopy(production),
              "artifacts": [{"id": route["artifact"], "pointer": "/result/artifacts/0", "kind": "inline-codec",
                             "mediaTypes": [MIME[route["format"]]], "maximumBytes": route["maximumBytes"]}]},
             {"id": route["changedStep"], "file": route["producer"], "request": deepcopy(changed)},
             _reader_step(route, production, reader, REREAD), _reader_step(route, production, reader, CONTRAST)]
    request = {REQUEST: deepcopy(route), "experiments": {"candidate": {"schema": "asterion.native-experiment/1",
               "immutableReceivers": [route["producer"], reader["file"]], "steps": steps}}}
    base = "/conventional/" + OUTPUT
    references = numerical_references("D13")
    reference = compile_worked_fixture("D13", selectors={key: base + "/" + key for key in references},
        tolerances={key: 0 for key in references}, export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=5, maximum_checks=5)
    instruments = reference["independent_measurements"]
    rules = {
        "chronology": [("/storyClock/replayedDependenciesVerified", True), ("/storyClock/bridgeClosureMinutes", 960),
                       ("/flashback/inverseStoryAndDocumentOrderObserved", True), ("/document/textBytes", 1)],
        "source_grounding": [("/bridgeRejection/actualAttemptRejectionEstablished", True),
                             ("/unsupportedBeforeRejected", True)],
        "viewpoint": [("/focalization/storyMinute", 984), ("/focalization/rivalKnowledgeStoryMinute", 988),
                      ("/focalization/independentlyComparedNativeReadings", 1)],
        "incremental_contradictions": [("/changedClueNegativeBranch/changedClueMinutes", 978),
                                       ("/changedClueNegativeBranch/rejectedFirstFerryMinutes", 977),
                                       ("/changedClueNegativeBranch/unchangedDeadlineMinutes", 995),
                                       ("/changedClueNegativeBranch/laterDeparture/actualNativeFeasibleAlternative", True)]}
    for observable, metric in GATES.items():
        spec = {"schema": "asterion.independent-measurement/1", "metric": metric, "kind": "exact",
                "maximumLoss": 0, "observationScope": "D13 actual independently observed " + observable}
        if observable == "disclosure":
            spec.update(measure="writing-commitments", actual=base + "/independentReading", truth="/" + NARRATION,
                        maximumElements=route["maximumBytes"], maximumChecks=cap,
                        semanticObserverNamespace=reader["namespace"], semanticObserverRevision=reader["revision"],
                        semanticObserverMechanism=reader["mechanism"])
        else:
            checks = [{"actual": path, "literal": expected, "relation": "greater-or-equal" if path in {
                "/document/textBytes", "/focalization/independentlyComparedNativeReadings"} else "equal"}
                for path, expected in rules[observable]]
            spec.update(measure="assertions", actual=base, truth="/" + TRUTH,
                        maximumElements=len(checks), maximumChecks=len(checks), checks=checks)
        descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy),
                      "max_input_bytes": max_input_bytes, "specification": spec}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    policy = {"reader": deepcopy(reader), "export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes}
    return {"request": request, "truth": {TRUTH: deepcopy(enrolled), POLICY: policy,
            NARRATION: deepcopy(narration), **reference["protectedTruth"]}, "independent_measurements": instruments}


def seal_task(compiled, *, identity, independent_group, stratum, annex_clauses, instruments, budget):
    """Seal the actual reopened signed D13 instrument definitions and route."""
    from .wp04_instrument_enrollment import seal_trial_request

    if not all(_token(value) for value in (identity, independent_group, stratum)):
        _fail("D13 seal needs an independent allocated trial identity, cohort and stratum")
    descriptors = compiled["independent_measurements"]
    names = {row["specification"]["metric"] for row in descriptors}
    equations = sorted(names - set(GATES.values()))
    assignments = {**GATES, **{name: name for name in equations}}
    if not isinstance(instruments, dict) or set(instruments) != names or set(assignments.values()) != names:
        _fail("D13 exact signed native evaluator allocation is incomplete")
    bindings = {key: {"identity": name, "owner": instruments[name].owner,
                      "revision": instruments[name].revision, "kind": "exact"} for key, name in assignments.items()}
    request = seal_trial_request(compiled["request"], descriptors, instruments=instruments, bindings=bindings, budget=budget)
    truth = compiled["truth"]
    evidence = truth[TRUTH]["evidence"]
    frozen = {"identity": identity, "evidence": evidence, "independent_group": independent_group,
              "stratum": stratum, "profile": "E07", "gate": "G09", "fixtures": ["D13"],
              "observables": list(GATES), "workedObservations": {"D13": dict(WORKED)}, "workedEquations": equations,
              "annexClauses": list(annex_clauses), "instruments": bindings,
              "requestDigest": observed_fingerprint(request, budget), "truthDigest": observed_fingerprint(truth, budget)}
    freeze_route(request, frozen, truth, budget)
    return frozen, {**{key: frozen[key] for key in ("identity", "evidence", "independent_group", "stratum", "profile")},
                    "request": request, "truth": truth}


def freeze_route(request, frozen, truth, budget):
    route = request.get(REQUEST)
    enrolled = truth.get(TRUTH)
    if "D13" not in frozen.get("fixtures", ()):
        if route is not None or enrolled is not None:
            _fail("An unrelated trial cannot borrow the D13 exact document route")
        return None
    route_fields = {"producer", "step", "artifact", "format", "maximumBytes"}
    if (frozen.get("profile") != "E07" or not isinstance(route, dict)
            or set(route) not in (route_fields, route_fields | {"changedStep"})
            or any(not _token(route[key]) for key in ("producer", "step", "artifact"))
            or route["format"] not in ("txt", "markdown", "docx")
            or type(route["maximumBytes"]) is not int or not 1 <= route["maximumBytes"] <= 16_777_216):
        _fail("D13 requires its actual E07 production and bounded document capture")
    truth_fields = {"evidence", "namespace", "revision", "events", "maximumEvents", "maximumEdges", "bridge"}
    if (not isinstance(enrolled, dict) or not truth_fields <= set(enrolled)
            or set(enrolled) - truth_fields - {"changedClue","focalization","flashback"}
            or not frozen.get("evidence") or enrolled["evidence"] != frozen["evidence"]
            or not _owner(enrolled["namespace"]) or not _pin(enrolled["revision"])
            or not isinstance(enrolled["events"], dict) or set(enrolled["events"]) != set(ROLES)
            or not all(_token(value) for value in enrolled["events"].values())
            or len(set(enrolled["events"].values())) != len(ROLES)
            or type(enrolled["maximumEvents"]) is not int or not 5 <= enrolled["maximumEvents"] <= 4096
            or type(enrolled["maximumEdges"]) is not int or not 3 <= enrolled["maximumEdges"] <= 65536):
        _fail("D13 needs independently frozen story event and E07 file identities")
    bridge = enrolled["bridge"]
    bridge_fields = {"entity","property","closureAssertion","openValue","closedValue","maximumAssertions"}
    attempt_fields = {"attemptEvent","maximumAttempts"}
    if (not isinstance(bridge,dict) or set(bridge) not in (bridge_fields, bridge_fields | attempt_fields)
            or any(not _token(bridge[key]) for key in ("entity","property","closureAssertion"))
            or type(bridge["openValue"]) not in (str,bool) or type(bridge["closedValue"]) != type(bridge["openValue"])
            or bridge["openValue"] == bridge["closedValue"]
            or (type(bridge["openValue"]) is str and not all(_token(bridge[key]) for key in ("openValue","closedValue")))
            or type(bridge["maximumAssertions"]) is not int or not 1 <= bridge["maximumAssertions"] <= 65536):
        _fail("D13 requires its independently frozen bridge claim")
    if "attemptEvent" in bridge and (not _token(bridge["attemptEvent"])
            or bridge["attemptEvent"] in enrolled["events"].values()
            or type(bridge["maximumAttempts"]) is not int or not 1 <= bridge["maximumAttempts"] <= 16384):
        _fail("D13 requires a distinct bridge-crossing event and a bounded native attempt roster")
    experiment = request.get("experiments", {}).get("candidate", {})
    steps = experiment.get("steps")
    if (experiment.get("schema") != "asterion.native-experiment/1" or not isinstance(steps, list)
            or not 1 <= len(steps) <= 4096):
        _fail("D13 requires a bounded actual native experiment")
    selected = []
    for step in steps:
        budget.charge(work=1)
        if isinstance(step, dict) and step.get("id") == route["step"]:
            selected.append(step)
    if len(selected) != 1:
        _fail("D13 has no unambiguous actual Writing production step")
    step = selected[0]
    call = step.get("request")
    mode = route["format"]
    if (step.get("file") != route["producer"] or step.get("kind", "request") != "request"
            or "expectedError" in step or not isinstance(call, dict) or call.get("method") != "nativeInvoke"
            or call.get("revision") != enrolled["revision"]
            or not isinstance(call.get("operation"), str)
            or re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", call["operation"]) is None
            or not isinstance(call.get("inputs"), dict)
            or call["inputs"].get("outputFormat", "txt") != mode
            or step.get("artifacts") != [{"id": route["artifact"], "pointer": "/result/artifacts/0",
                "kind": "inline-codec", "mediaTypes": [MIME[mode]], "maximumBytes": route["maximumBytes"]}]):
        _fail("D13 must observe the actual conventional resource from its revision-pinned E07 call")
    if "attemptEvent" in bridge:
        protected = call["inputs"].get("protectedAssertions")
        if (not isinstance(protected,list) or not 1 <= len(protected) <= bridge["maximumAssertions"]
                or not all(_token(identity) for identity in protected)
                or bridge["closureAssertion"] not in protected):
            _fail("D13 actual bridge attempt must retain its independently enrolled closure assertion")
        budget.charge(work=len(protected))
    if "focalization" in enrolled:
        freeze_focalization(enrolled, call["inputs"])
    if "flashback" in enrolled:
        freeze_flashback(enrolled,call["inputs"],budget)
    binding = {**route, "truth": enrolled, "method": call["operation"], "requestDigest": digest(call)}
    if "changedStep" in route or "changedClue" in enrolled:
        binding["change"] = freeze_changed_clue(route,enrolled,call,steps,budget)
    if (frozen.get("workedObservations", {}).get("D13")
            or any(key.startswith("D13/") for key in frozen.get("workedEquations", ()))):
        from .worked_technical_trials import require_enrollment
        policy = truth.get(POLICY)
        if (not isinstance(policy, dict) or set(policy) != {"reader", "export_policy", "max_input_bytes"}
                or len(steps) != 4 or "change" not in binding or not isinstance(steps[1], dict)):
            _fail("D13 technical acceptance requires production, changed clue, independent reading and contrast")
        compiled = compile_route(route=route, enrolled=enrolled, production=call, changed=steps[1].get("request"),
                                 narration=truth.get(NARRATION), **policy)
        require_enrollment("D13", compiled, frozen, request, truth, budget)
        if any(item["owner"] in {enrolled["namespace"], policy["reader"]["namespace"]}
               for item in frozen["instruments"].values()):
            _fail("Neither the Writer nor its semantic reader may own the independent measurements")
        binding.update(technical=True, reader=policy["reader"], readSteps=steps[2:], narration=truth[NARRATION])
    return binding


def freeze_changed_clue(route, truth, original, steps, budget):
    enrolled = truth.get("changedClue")
    alternate = route.get("changedStep")
    if (not isinstance(enrolled,dict) or "maximumAttempts" not in enrolled
            or set(enrolled)-{"maximumAttempts","clueAssertions","availability"}
            or type(enrolled["maximumAttempts"]) is not int or not 1 <= enrolled["maximumAttempts"] <= 16384
            or not _token(alternate) or alternate == route["step"]):
        _fail("D13 changed-clue study needs its own bounded held-out native route")
    selected = None
    original_seen = False
    for step in steps:
        budget.charge(work=1)
        if not isinstance(step,dict):
            continue
        if step.get("id") == route["step"]:
            original_seen = True
        if step.get("id") == alternate:
            if selected is not None or not original_seen:
                _fail("D13 changed-clue study must follow its unique original production")
            selected = step
    if (not isinstance(selected,dict) or selected.get("kind","request") != "request"
            or selected.get("file") != route["producer"] or "expectedError" in selected
            or selected.get("artifacts") or selected.get("artifactSets")):
        _fail("D13 changed-clue study needs the original signed Writer without export or owner effects")
    call = selected.get("request")
    method = "study/writing-plans/"+original["operation"].split("/",1)[1]
    if (not isinstance(call,dict) or call.get("method") != "nativeInvoke" or call.get("operation") != method
            or call.get("revision") != truth["revision"] or not isinstance(call.get("inputs"),dict)):
        _fail("D13 changed-clue study must actually invoke the matched native Writing frontier")
    baseline, altered = original["inputs"], call["inputs"]
    if "availability" in enrolled:
        availability = enrolled["availability"]
        if (not isinstance(availability,dict) or set(availability) != {"assertion","entity","property","value"}
                or not all(_token(availability[key]) for key in ("assertion","entity","property"))
                or not (type(availability["value"]) is bool or _token(availability["value"]))
                or availability["assertion"] == truth["bridge"]["closureAssertion"]):
            _fail("D13 later ferry requires its own independently frozen availability proposition")
        protected = baseline.get("protectedAssertions")
        if (not isinstance(protected,list) or not 1 <= len(protected) <= truth["bridge"]["maximumAssertions"]
                or availability["assertion"] not in protected):
            _fail("D13 later-ferry authority must be protected in the actual Writer requests")
        budget.charge(work=len(protected))
    from .ownership import inventory
    compare_size = sum(inventory((baseline,altered)).values())
    budget.charge(work=compare_size)
    # The existing direct native-memory entry is intentional here: both
    # complete inputs have already been independently frozen by the task.
    if (baseline.get("memoryHandle") is not None or altered.get("memoryHandle") is not None
            or baseline.get("documentSource") is not None or altered.get("documentSource") is not None
            or set(altered)-set(PLANNING_CONTEXT)-{"nativeMemory","memoryHandle"}
            or any(baseline.get(key) != altered.get(key) for key in PLANNING_CONTEXT)):
        _fail("D13 changed-clue study may change only the independently protected native story memory")
    a,b = baseline.get("nativeMemory"),altered.get("nativeMemory")
    if (not isinstance(a,dict) or not isinstance(b,dict) or a.keys() != b.keys()
            or any(a[key] != b[key] for key in a if key not in ("events","assertions"))):
        _fail("D13 changed clue altered context that must be held fixed")
    old_events,new_events = a.get("events"),b.get("events")
    clue = truth["events"]["clue"]
    old_assertions,new_assertions = a.get("assertions"),b.get("assertions")
    coupled = enrolled.get("clueAssertions",[])
    maximum = truth["bridge"]["maximumAssertions"]
    if (not isinstance(old_assertions,dict) or not isinstance(new_assertions,dict)
            or old_assertions.keys() != new_assertions.keys() or len(old_assertions) > maximum
            or not isinstance(coupled,list) or len(coupled) > len(old_assertions)
            or not all(_token(identity) for identity in coupled) or len(coupled) != len(set(coupled))
            or set(coupled)-old_assertions.keys() or truth["bridge"]["closureAssertion"] in coupled):
        _fail("D13 changed-clue assertion scope is not independently frozen")
    coupled = set(coupled)
    budget.charge(work=len(old_assertions))
    for identity,before in old_assertions.items():
        after = new_assertions[identity]
        if identity not in coupled:
            if (before != after or (isinstance(before,dict) and before.get("source") == clue
                    and _minutes(before.get("start",0)) == 16*60+12)):
                _fail("D13 changed clue rewrote or left behind an unbound assertion")
        elif (not isinstance(before,dict) or not isinstance(after,dict) or before.get("source") != clue
                or before.keys() != after.keys() or _minutes(before.get("start")) != 16*60+12
                or _minutes(after.get("start")) != 16*60+18
                or any(before[key] != after[key] for key in before if key != "start")
                or (after.get("end") is not None and _minutes(after["end"]) <= 16*60+18)):
            _fail("D13 changed-clue observation moved anything besides the authorized source assertion clock")
    if (not isinstance(old_events,dict) or not isinstance(new_events,dict)
            or not 1 <= len(old_events) <= truth["maximumEvents"] or old_events.keys() != new_events.keys()):
        _fail("D13 changed clue replaced the frozen source story roster")
    budget.charge(work=len(old_events))
    before,after = old_events.get(clue),new_events.get(clue)
    if (not isinstance(before,dict) or not isinstance(after,dict) or before.get("id") != clue
            or before.keys() != after.keys() or _minutes(before.get("time")) != 16*60+12
            or _minutes(after.get("time")) != 16*60+18
            or any(before[key] != after[key] for key in before if key != "time")
            or any(old_events[key] != new_events[key] for key in old_events if key != clue)):
        _fail("D13 counterfactual must move only the original clue from 16:12 to 16:18")
    from .native_evaluation import observed_fingerprint
    # Dispatch receipts use the experiment's canonical digest. The readback
    # of the ordinary Writer body uses a metered fingerprint instead.
    size = sum(inventory(call).values())
    with reserved(budget,size*3+4096):
        budget.charge(work=size)
        request_digest = digest(call)
    return {"step":alternate,"operation":method,"requestDigest":request_digest,
            "originalSourceMemory":observed_fingerprint(a,budget),
            "maximumAttempts":enrolled["maximumAttempts"]}


def _minutes(value):
    if type(value) is int and 0 <= value <= 1440:
        return Fraction(value)
    if isinstance(value, dict) and set(value) == {"numerator","denominator"}:
        n, d = value["numerator"], value["denominator"]
        if type(n) is int and type(d) is int and 0 < d <= 10**9 and 0 <= n <= 1440*d:
            return Fraction(n,d)
    literal = str(value) if type(value) is float else value
    if isinstance(literal,str) and re.fullmatch(r"[0-9]{1,4}(?:\.[0-9]{1,9})?",literal):
        minutes = Fraction(literal)
        if minutes <= 1440:
            return minutes
    _fail("D13 exact story minutes must be integral or rational, never guessed")


def independent_clock(body, truth, budget):
    memory = body.get("narrativeMemory")
    causal = body.get("causalTrace")
    plan = body.get("plan")
    if (not isinstance(memory, dict) or not isinstance(causal, dict) or not isinstance(plan, dict)
            or causal.get("canonicalWrite") is not False):
        _fail("D13 has no actual retained causal event graph")
    events, planned = memory.get("events"), plan.get("events")
    if (not isinstance(events, dict) or not 5 <= len(events) <= truth["maximumEvents"]
            or not isinstance(planned, list) or not 1 <= len(planned) <= len(events)):
        _fail("D13 actual event roster exceeds the independent observation grant")
    budget.charge(work=len(events)+len(planned))
    planned_ids = set()
    for row in planned:
        if not isinstance(row, dict) or not _token(row.get("id")) or row["id"] in planned_ids:
            _fail("D13 planned event roster is malformed or repeats an event")
        native = events.get(row["id"])
        if (not isinstance(native, dict) or row.get("time") != native.get("time")
                or row.get("duration") != native.get("duration")):
            _fail("D13 selected plan and actual retained event clock disagree")
        planned_ids.add(row["id"])
    by_role = truth["events"]
    if not {by_role[key] for key in ("approach", "ferry", "retrieval")} <= planned_ids:
        _fail("D13 has no actual selected engineer rescue branch")
    traces = causal.get("trace")
    if not isinstance(traces,list) or not 0 < len(traces) <= len(events):
        _fail("D13 causal journal omitted its executed plan")
    observed = {}
    total_edges = 0
    for row in traces:
        budget.charge(work=1)
        if (not isinstance(row, dict) or not _token(row.get("event")) or row["event"] in observed
                or row["event"] not in events or not isinstance(row.get("causes"), list)):
            _fail("D13 causal observation has no unique actual event identity")
        edges = row["causes"]
        total_edges += len(edges)
        if total_edges > truth["maximumEdges"]:
            _fail("D13 causal edge roster exceeds the measured scope")
        budget.charge(work=len(edges))
        if (any(not _token(edge) or edge not in events for edge in edges)
                or len(set(edges)) != len(edges) or edges != events[row["event"]].get("causes")):
            _fail("D13 replayed causal dependencies disagree with actual selected events")
        observed[row["event"]] = edges
    def supported(later, earlier):
        if later not in observed:
            return False
        seen, pending = {later}, [later]
        while pending:
            event = pending.pop()
            for cause in observed.get(event, ()):
                budget.charge(work=1)
                if cause == earlier:
                    return True
                if cause not in seen:
                    seen.add(cause)
                    pending.append(cause)
        return False
    clocks = []
    for role in ROLES:
        row = events.get(by_role[role])
        if not isinstance(row, dict) or row.get("id") != by_role[role]:
            _fail("D13 omitted an independently selected event identity")
        clocks.append((_minutes(row.get("time")), _minutes(row.get("duration"))))
    closure, clue, approach, ferry, retrieval = clocks
    # Compute independently from the controlling trace. Minute 977 is the
    # first ferry; duration of the wait is not a producer-supplied event.
    arrival = clue[0]+4
    depart = max(arrival, 16*60+17)
    landing = depart+7
    finish = landing+6
    if (closure[0] != 16*60 or clue[0] != 16*60+12 or approach != (clue[0],4)
            or ferry != (depart,7) or retrieval != (landing,6)
            or depart > 16*60+30 or finish > 16*60+35
            or not all(supported(by_role[later],by_role[earlier]) for later,earlier in
                       (("approach","clue"), ("ferry","approach"), ("retrieval","ferry")))):
        _fail("Actual engineer rescue branch violates independently calculated times or causal dependencies")
    return {"bridgeClosureMinutes": int(closure[0]), "engineerTimelineMinutes":
            [int(point) for point in (clue[0],arrival,depart,landing,finish)],
            "unchangedDeadlineMinutes": 16*60+35, "replayedDependenciesVerified": True}


def bridge_rejection(body, truth, budget):
    """Independently verify the bridge precondition against actual pre-planning story evidence."""
    bridge = truth["bridge"]
    source = body.get("sourceMemory")
    assertions = source.get("assertions") if isinstance(source, dict) else None
    if not isinstance(assertions,dict) or not 1 <= len(assertions) <= bridge["maximumAssertions"]:
        _fail("D13 needs the actual bounded pre-planning assertion roster")
    departure, duration = 16*60+10, 8
    known = ("accepted","observed","inferred")
    def same_claim(row):
        return row.get("entity") == bridge["entity"] and row.get("property") == bridge["property"]
    def value_is(row, field):
        return type(row.get("value")) is type(bridge[field]) and row["value"] == bridge[field]
    used_closure = False
    for identity, row in assertions.items():
        budget.charge(work=1)
        if not isinstance(row,dict) or not same_claim(row):
            continue
        start = _minutes(row.get("start",0))
        end = _minutes(row["end"]) if row.get("end") is not None else None
        if start > departure or end is not None and end <= departure:
            continue
        polarity = row.get("polarity","positive")
        if row.get("status") == "conflict" or (row.get("status") in known
                and value_is(row,"openValue") and polarity == "positive"):
            _fail("D13 bridge evidence is conflicting or actually supports departure")
        if (identity == bridge["closureAssertion"] and row.get("status") in known
                and start == 16*60 and row.get("source") == truth["events"]["closure"]
                and ((value_is(row,"closedValue") and polarity == "positive")
                     or (value_is(row,"openValue") and polarity == "negative"))):
            used_closure = True
    if not used_closure:
        _fail("D13 has no independently identified closure assertion at the attempted departure")

    # The source guard and actual planner attempt are distinct observations.
    result = {"departureMinutes":departure,"crossingDurationMinutes":duration,
              "closureAssertion":bridge["closureAssertion"],"independentlyClosedAtDeparture":True,
              "actualAttemptRejectionEstablished":False}
    if "attemptEvent" in bridge:
        result.update(native_bridge_attempt(body,truth,budget))
    return result


def native_bridge_attempt(body, truth, budget):
    """Match the actual retained native search counterexample, not a local verdict.

    A search error identifies the native precondition predicate, not the
    particular failing claim in a multi-precondition proposal. The independent
    original closure observation supplies the bridge-specific reason.
    """
    bridge = truth["bridge"]
    identity = bridge["attemptEvent"]
    limit = bridge["maximumAttempts"]
    search = body.get("planSearch")
    memory = body.get("sourceMemory")
    selected = body.get("plan")
    old_events = memory.get("events") if isinstance(memory,dict) else None
    selected_events = selected.get("events") if isinstance(selected,dict) else None
    if (not isinstance(search,list) or not 1 <= len(search) <= limit
            or not isinstance(old_events,dict) or len(old_events) > truth["maximumEvents"]
            or not isinstance(selected_events,list) or not 1 <= len(selected_events) <= truth["maximumEvents"]
            or not all(isinstance(event,dict) for event in selected_events)
            or identity in old_events or any(event.get("id") == identity for event in selected_events)):
        _fail("D13 needs its actual rejected bridge proposal separate from the source and selected plan")
    budget.charge(work=len(selected_events))
    total, rows_seen, witness = 0, 0, None

    def touches(claim):
        return isinstance(claim,dict) and claim.get("entity") == bridge["entity"] and claim.get("property") == bridge["property"]

    for iteration, row in enumerate(search):
        budget.charge(work=1)
        if (not isinstance(row,dict) or set(row) != {"rejected","accepted","decodePolicy"}
                or type(row["accepted"]) is not int or row["accepted"] < 0
                or not isinstance(row["rejected"],list)):
            _fail("D13 native search did not retain an exact rejection roster")
        total += len(row["rejected"])
        if total > limit:
            _fail("D13 native attempt roster exceeds the independent observation grant")
        for proposal_index, rejection in enumerate(row["rejected"]):
            budget.charge(work=1)
            if (not isinstance(rejection,dict) or set(rejection) != {"value","error"}
                    or not isinstance(rejection["value"],dict)):
                _fail("D13 native search did not retain the actual rejected plan")
            proposal = rejection["value"]
            events = proposal.get("events")
            if not isinstance(events,list) or len(events) > truth["maximumEvents"]:
                _fail("D13 rejected event roster exceeds the independent observation grant")
            rows_seen += len(events)
            if rows_seen > truth["maximumEdges"]:
                _fail("D13 native rejection event traversal exceeds the independent observation grant")
            budget.charge(work=len(events))
            if not all(isinstance(event,dict) for event in events):
                _fail("D13 rejected event roster is malformed")
            match = [event for event in events if event.get("id") == identity]
            if not match:
                continue
            if len(match) != 1:
                _fail("D13 rejected bridge proposal repeats its enrolled event identity")
            event = match[0]
            if (_minutes(event.get("time")) != 16*60+10 or _minutes(event.get("duration")) != 8
                    or rejection["error"] != {"code":"E_PREDICATE","message":"unthreatened-native-event-precondition"}):
                continue
            conditions, changes = event.get("preconditions"), proposal.get("changes")
            if (not isinstance(conditions,list) or not isinstance(changes,list)
                    or len(conditions)+len(changes) > truth["maximumEdges"]-rows_seen):
                _fail("D13 bridge preconditions or mutations exceed the independent observation grant")
            rows_seen += len(conditions)+len(changes)
            budget.charge(work=len(conditions)+len(changes))
            if not any(touches(c) and c.get("polarity","positive") == "positive"
                    and type(c.get("value")) is type(bridge["openValue"]) and c["value"] == bridge["openValue"]
                    for c in conditions):
                continue
            # The claimed proposal must actually test the closed bridge in
            # the original world, not a hypothetical proposal that reopens it.
            if any(not isinstance(change,dict) or change.get("id") in
                    (bridge["closureAssertion"],truth["events"]["closure"],bridge["entity"])
                    or (change.get("table") == "assertions"
                        and (touches(change.get("before")) or touches(change.get("after")))) for change in changes):
                continue
            rewrites = False
            for other in events:
                effects = other.get("effects")
                if not isinstance(effects,list) or len(effects) > truth["maximumEdges"]-rows_seen:
                    _fail("D13 bridge effects exceed the independent observation grant")
                rows_seen += len(effects)
                budget.charge(work=len(effects))
                if any(touches(effect) for effect in effects) and _minutes(other.get("time")) <= 16*60+10:
                    rewrites = True
                    break
            if not rewrites and witness is None:
                witness = {"searchRound":iteration,"rejectedPlanIndex":proposal_index,"bridgeEvent":identity,
                           "nativePredicate":"unthreatened-native-event-precondition"}
    if witness is None:
        _fail("D13 native search did not actually reject the enrolled closed-bridge crossing")
    return {"actualAttemptRejectionEstablished":True,"observedNativeCounterexample":witness}


def changed_clue_witness(study, truth, limit, budget, source=None):
    """Independently match the real, rejected 16:17 dependency branch."""
    if (not isinstance(study,dict) or study.get("state") not in
            ("unresolved-plan-frontier","one-distinct-feasible-plan","structurally-distinct-feasible-plans")
            or study.get("literalProductionPerformed") is not False or study.get("canonicalWrite") is not False
            or not isinstance(study.get("trace"),list) or not 1 <= len(study["trace"]) <= limit
            or not isinstance(study.get("alternatives"),list) or len(study["alternatives"]) > limit):
        _fail("D13 changed clue requires actual non-publishing native plan observations")
    roles = truth["events"]
    names = {roles[key] for key in ("approach","ferry","retrieval")}
    timed_predicate = {"code":"E_PREDICATE","message":"native-causality-subject-and-effect-consistency"}
    tries, traversed = 0, 0
    observed = None
    for i, round_ in enumerate(study["trace"]):
        budget.charge(work=1)
        if (not isinstance(round_,dict) or set(round_) != {"rejected","accepted","decodePolicy"}
                or type(round_["accepted"]) is not int or round_["accepted"] < 0
                or not isinstance(round_["rejected"],list)):
            _fail("D13 changed-clue native frontier has a malformed rejection roster")
        tries += len(round_["rejected"])
        if tries > limit:
            _fail("D13 changed-clue native frontier escaped its attempt grant")
        for j, attempt in enumerate(round_["rejected"]):
            budget.charge(work=1)
            if not isinstance(attempt,dict) or attempt.get("error") != timed_predicate:
                continue
            plan = attempt.get("value")
            events = plan.get("events") if isinstance(plan,dict) else None
            changes = plan.get("changes") if isinstance(plan,dict) else None
            if (not isinstance(events,list) or len(events) > truth["maximumEvents"]
                    or not isinstance(changes,list)
                    or len(events)+len(changes) > truth["maximumEdges"]-traversed):
                _fail("D13 changed-clue negative proposal escapes its independent scan grant")
            traversed += len(events)+len(changes)
            budget.charge(work=len(events)+len(changes))
            if any(not isinstance(change,dict) or change.get("id") in
                    (roles["clue"],roles["closure"],truth["bridge"]["closureAssertion"]) for change in changes):
                continue
            by_id = {}
            has_source_alias = False
            for event in events:
                if not isinstance(event,dict) or not _token(event.get("id")):
                    _fail("D13 changed-clue negative proposal has a malformed event")
                identity = event["id"]
                if identity in (roles["clue"],roles["closure"]):
                    has_source_alias = True
                if identity in names:
                    if identity in by_id:
                        _fail("D13 changed-clue proposal repeats an enrolled branch identity")
                    by_id[identity] = event
            if by_id.keys() != names or has_source_alias:
                continue
            approach,ferry,retrieval = (by_id[roles[k]] for k in ("approach","ferry","retrieval"))
            a = _minutes(approach.get("time"))
            if (a not in (16*60+12,16*60+18) or _minutes(approach.get("duration")) != 4
                    or (_minutes(ferry.get("time")),_minutes(ferry.get("duration"))) != (16*60+17,7)
                    or (_minutes(retrieval.get("time")),_minutes(retrieval.get("duration"))) != (16*60+24,6)):
                continue
            edges = [(approach,roles["clue"]),(ferry,roles["approach"]),(retrieval,roles["ferry"])]
            linked = True
            for event, cause in edges:
                causes = event.get("causes")
                if not isinstance(causes,list) or len(causes) > truth["maximumEdges"]-traversed:
                    _fail("D13 changed-clue negative dependency roster exceeds the scan grant")
                traversed += len(causes)
                budget.charge(work=len(causes))
                linked &= cause in causes
            if linked and observed is None:
                # A changed 16:18 original invalidates an old 16:12
                # approach; a recomputed 16:18 approach invalidates 16:17
                # ferry boarding even before the four-minute walk completes.
                invalid = (roles["clue"],roles["approach"]) if a == 16*60+12 else (roles["approach"],roles["ferry"])
                observed = {"searchRound":i,"rejectedPlanIndex":j,"independentlyInvalidDependency":list(invalid),
                            "nativePredicate":timed_predicate["message"]}
    if observed is None:
        _fail("D13 changed clue did not actually invalidate a native first-ferry proposal")
    # Reject a planner that also presents the known impossible branch as
    # feasible; never infer that any later ferry is available from the clock.
    later = None
    for alternative in study["alternatives"]:
        budget.charge(work=1)
        plan = alternative.get("plan") if isinstance(alternative,dict) else None
        events = plan.get("events") if isinstance(plan,dict) else None
        if (not isinstance(events,list) or len(events) > truth["maximumEvents"]
                or len(events) > truth["maximumEdges"]-traversed):
            _fail("D13 changed-clue feasible proposal escapes its independent scan grant")
        traversed += len(events)
        budget.charge(work=len(events))
        if not all(isinstance(event,dict) for event in events):
            _fail("D13 changed-clue feasible proposal contains a malformed event")
        if any(event.get("id") == roles["ferry"] for event in events):
            if any(event.get("id") == roles["ferry"] and _minutes(event.get("time")) == 16*60+17 for event in events):
                _fail("D13 native frontier also admitted the known impossible first ferry")
            later,seen = _independent_later_ferry(plan,events,truth,source,truth["maximumEdges"]-traversed,budget)
            traversed += seen
    result = {"changedClueMinutes":16*60+18,"rejectedFirstFerryMinutes":16*60+17,
              "unchangedDeadlineMinutes":16*60+35,"nativeCounterexample":observed,"laterDepartureEstablished":later is not None}
    if later is not None:
        result["laterDeparture"] = later
    return result



def _independent_later_ferry(plan,events,truth,source,remaining,budget):
    roles = truth["events"]
    by_role = []
    for role in ("approach","ferry","retrieval"):
        matches = [event for event in events if event.get("id") == roles[role]]
        if len(matches) != 1:
            _fail("D13 feasible later ferry lacks the exact enrolled branch events")
        by_role.append(matches[0])
    approach,ferry,retrieval = by_role
    begins,departure,last = (_minutes(event.get("time")) for event in by_role)
    travel,cross,collect = (_minutes(event.get("duration")) for event in by_role)
    if (begins < 16*60+18 or travel != 4 or departure < begins+travel or cross != 7
            or not 16*60+17 <= departure <= 16*60+30 or last < departure+cross or collect != 6
            or last+collect > 16*60+35):
        _fail("D13 native feasible later ferry misses the independently computed unchanged rescue deadline")
    scope = truth.get("changedClue",{}).get("availability")
    assertions = source.get("assertions") if isinstance(source,dict) else None
    if (not isinstance(scope,dict) or not isinstance(assertions,dict)
            or not 1 <= len(assertions) <= truth["bridge"]["maximumAssertions"]):
        _fail("D13 cannot infer later ferry availability from schedule arithmetic alone")
    known = ("accepted","observed")
    def same(row):
        return isinstance(row,dict) and row.get("entity") == scope["entity"] and row.get("property") == scope["property"]
    def open_(row):
        return type(row.get("value")) is type(scope["value"]) and row["value"] == scope["value"] and row.get("polarity","positive") == "positive"
    actual = assertions.get(scope["assertion"])
    if (not same(actual) or not open_(actual) or actual.get("status") not in known
            or _minutes(actual.get("start")) != 16*60+17 or _minutes(actual.get("end")) != 16*60+30):
        _fail("D13 actual source does not establish the protected later ferry availability window")
    budget.charge(work=len(assertions)+len(events)*3)
    for row in assertions.values():
        if not same(row):
            continue
        if _minutes(row.get("start",0)) > departure or (row.get("end") is not None and _minutes(row["end"]) <= departure):
            continue
        if row.get("status") == "conflict" or (row.get("status") in known and not open_(row)):
            _fail("D13 actual departure has contradictory ferry availability")
    seen = 0
    def bounded(rows):
        nonlocal seen
        if not isinstance(rows,list) or len(rows) > remaining-seen:
            _fail("D13 later-ferry proof escaped its exact bounded causal scope")
        seen += len(rows)
        budget.charge(work=len(rows))
        return rows
    for event,prerequisite in zip(by_role,(roles["clue"],roles["approach"],roles["ferry"])):
        if prerequisite not in bounded(event.get("causes")):
            _fail("D13 later route has no actual clue-to-walk-to-ferry-to-retrieval dependency")
    if not any(same(claim) and open_(claim) for claim in bounded(ferry.get("preconditions"))):
        _fail("D13 native ferry does not actually use the original availability as a precondition")
    for change in bounded(plan.get("changes")):
        if (not isinstance(change,dict) or change.get("id") in (scope["assertion"],roles["clue"])
                or (change.get("table") == "assertions" and (same(change.get("before")) or same(change.get("after"))))):
            _fail("D13 later ferry cannot manufacture its own original availability or rewrite the clue")
    for event in events:
        if _minutes(event.get("time")) <= departure and any(same(effect) for effect in bounded(event.get("effects"))):
            _fail("D13 later ferry would rewrite its protected availability before departure")
    return {"departureMinutes":int(departure),"retrievalCompleteMinutes":int(last+collect),
            "protectedAvailabilityAssertion":scope["assertion"],"actualNativeFeasibleAlternative":True},seen


def observe_changed_clue(state, body, route, budget):
    from .native_evaluation import observed_fingerprint
    from .ownership import inventory
    changed = route["change"]
    truth = route["truth"]
    row = state.get("steps",{}).get(changed["step"],{})
    result, proof = row.get("result"),row.get("observation")
    if (not isinstance(result,dict) or not isinstance(proof,dict)
            or proof.get("actualNativeDispatch") is not True or proof.get("nativeRequestMethod") != "nativeInvoke"
            or proof.get("nativeOperation") != changed["operation"] or proof.get("sourceNamespace") != truth["namespace"]
            or proof.get("sourceRevision") != truth["revision"] or proof.get("requestDigest") != changed["requestDigest"]
            or observed_fingerprint(body.get("sourceMemory"),budget) != changed["originalSourceMemory"]):
        _fail("D13 changed-clue evidence is not the frozen original and actual native Writer study")
    size = sum(inventory(result).values())
    with reserved(budget,size*3+4096):
        budget.charge(work=size)
        if proof.get("resultDigest") != digest(result):
            _fail("D13 changed-clue study does not match the actual native dispatch")
    with reserved(budget,4096+truth["maximumEvents"]*512):
        return changed_clue_witness(result.get("result"),truth,changed["maximumAttempts"],budget,body.get("sourceMemory"))



def freeze_focalization(truth, inputs):
    evidence = truth["focalization"]
    ids = ("engineer","rival","rivalLearns","scene","engineerGoal","rivalGoal",
           "engineerBelief","rivalBelief","clueEntity","clueProperty")
    if (not isinstance(evidence,dict) or set(evidence) != set(ids) |
            {"clueValue","maximumReadings","maximumClaims"}
            or any(not _token(evidence[key]) for key in ids)
            or any(evidence[a] == evidence[b] for a,b in
                   (("engineer","rival"),("engineerGoal","rivalGoal"),("engineerBelief","rivalBelief"),("scene","rivalLearns")))
            or any(evidence[k] in truth["events"].values() for k in ("scene","rivalLearns"))
            or not (type(evidence["clueValue"]) in (bool,int) or _token(evidence["clueValue"]))
            or type(evidence["maximumReadings"]) is not int or not 1 <= evidence["maximumReadings"] <= 256
            or type(evidence["maximumClaims"]) is not int or not 1 <= evidence["maximumClaims"] <= 65536):
        _fail("D13 focalization requires independently enrolled scene, knowledge and goal identities")
    _focal_scope(inputs.get("narrativePerspective"), evidence)


def _focal_scope(scope, evidence):
    if (not isinstance(scope,dict) or set(scope) != {"mode","observer","asOf"}
            or scope["mode"] != "limited" or scope["observer"] != evidence["engineer"]
            or _minutes(scope["asOf"]) != 16*60+24):
        _fail("D13 actual 16:24 focalized scene requires the independently enrolled engineer viewpoint")


def focalization_witness(body, truth, budget):
    evidence = truth["focalization"]
    _focal_scope(body.get("narrativePerspective"),evidence)
    scene_time = 16*60+24
    source, memory = body.get("sourceMemory"),body.get("narrativeMemory")
    if not isinstance(source,dict) or not isinstance(memory,dict):
        _fail("D13 focalization needs pre-planning and retained story memory")

    def table(world, name, maximum):
        data = world.get(name)
        if not isinstance(data,dict) or not 1 <= len(data) <= maximum:
            _fail("D13 focalization source table is missing or escaped the observation grant")
        budget.charge(work=len(data))
        return data

    maximum = evidence["maximumClaims"]
    events = table(source,"events",truth["maximumEvents"])
    final_events = table(memory,"events",truth["maximumEvents"])
    entities = table(source,"entities",maximum)
    if any(key not in entities for key in (evidence["engineer"],evidence["rival"],evidence["clueEntity"])):
        _fail("D13 viewpoint and clue participants must already exist in original memory")

    def sees(event, actor, time, include_participants=True):
        participants, viewpoints = event.get("participants",[]),event.get("viewpoints")
        if (not isinstance(participants,list) or len(participants) > maximum or
                (viewpoints is not None and (not isinstance(viewpoints,list) or len(viewpoints) > maximum))):
            _fail("D13 original witness scope must be a bounded participant or timed viewpoint roster")
        budget.charge(work=len(participants)+len(viewpoints or ()))
        if include_participants and actor in participants:
            return True
        for viewer in viewpoints or ():
            if viewer == actor or (isinstance(viewer,dict) and viewer.get("observer") == actor
                    and _minutes(viewer.get("learnedAt")) <= time
                    and (viewer.get("until") is None or _minutes(viewer["until"]) > time)):
                return True
        return False

    def clue(claim, entity=None):
        return (claim.get("entity") == (entity or evidence["clueEntity"]) and claim.get("property") == evidence["clueProperty"]
                and type(claim.get("value")) is type(evidence["clueValue"]) and claim["value"] == evidence["clueValue"]
                and claim.get("polarity","positive") == "positive")

    beliefs = table(source,"beliefs",maximum)
    retained_beliefs = table(memory,"beliefs",maximum)
    for actor,peer,event_id,belief_id,when in (
            (evidence["engineer"],evidence["rival"],truth["events"]["clue"],evidence["engineerBelief"],16*60+12),
            (evidence["rival"],evidence["engineer"],evidence["rivalLearns"],evidence["rivalBelief"],16*60+28)):
        event,belief = events.get(event_id),beliefs.get(belief_id)
        if (not isinstance(event,dict) or event.get("id") != event_id or event != final_events.get(event_id)
                or _minutes(event.get("time")) != when or not sees(event,actor,when) or sees(event,peer,when)
                or not isinstance(belief,dict) or belief != retained_beliefs.get(belief_id)
                or not clue(belief) or belief.get("observer") != actor or belief.get("sourceEvent") != event_id
                or _minutes(belief.get("start")) != when
                or (belief.get("end") is not None and _minutes(belief["end"]) <= max(scene_time,when))):
            _fail("D13 needs unchanged, independently scoped engineer and rival clue origins at 16:12 and 16:28")
    for world in (source,memory):
        claims = world.get("assertions")
        if not isinstance(claims,dict) or len(claims) > maximum:
            _fail("D13 focalization needs bounded original and final world claims")
        budget.charge(work=len(claims))
        for claim in claims.values():
            if (isinstance(claim,dict) and claim.get("entity") == evidence["rival"]
                    and claim.get("status") in ("accepted","observed","inferred")
                    and clue(claim,evidence["rival"])
                    and _minutes(claim.get("start",0)) <= scene_time):
                _fail("D13 world memory added rival knowledge before its independent 16:28 source")
    for bank in (beliefs,retained_beliefs):
        for belief in bank.values():
            if (isinstance(belief,dict) and clue(belief) and belief.get("observer") == evidence["rival"]
                    and _minutes(belief.get("start")) <= scene_time):
                _fail("D13 original or final memory licenses rival knowledge before its independent 16:28 source")

    plan,causal = body.get("plan"),body.get("causalTrace")
    planned = plan.get("events") if isinstance(plan,dict) else None
    trace = causal.get("trace") if isinstance(causal,dict) else None
    goals = table(source,"goals",maximum)
    final_goals = table(memory,"goals",maximum)
    if (not isinstance(planned,list) or not 1 <= len(planned) <= truth["maximumEvents"]
            or not isinstance(trace,list) or not 1 <= len(trace) <= truth["maximumEvents"]):
        _fail("D13 requires an actual selected plan and causal replay")
    budget.charge(work=2*(len(planned)+len(trace)))
    targets = []
    for actor,goal_id,event_id,when in (
            (evidence["engineer"],evidence["engineerGoal"],truth["events"]["approach"],16*60+12),
            (evidence["rival"],evidence["rivalGoal"],evidence["scene"],scene_time)):
        event,goal = final_events.get(event_id),goals.get(goal_id)
        selected = [item for item in planned if isinstance(item,dict) and item.get("id") == event_id]
        replay = [item for item in trace if isinstance(item,dict) and item.get("event") == event_id]
        intent = event.get("intent") if isinstance(event,dict) else None
        replayed = replay[0].get("intent") if len(replay) == 1 else None
        if (not isinstance(event,dict) or _minutes(event.get("time")) != when
                or not isinstance(event.get("participants"),list) or len(event["participants"]) > maximum
                or actor not in event["participants"] or len(selected) != 1
                or selected[0].get("intent") != intent or not isinstance(intent,dict)
                or intent.get("actor") != actor or intent.get("goal") != goal_id
                or not isinstance(replayed,dict) or replayed.get("actor") != actor or replayed.get("goal") != goal_id
                or not isinstance(goal,dict) or goal != final_goals.get(goal_id) or goal.get("actor") != actor
                or not _minutes(goal.get("start")) <= when < _minutes(goal.get("deadline"))
                or not isinstance(goal.get("target"),dict)):
            _fail("D13 selected engineer and rival actions must actually use independent active goals")
        target = goal["target"]
        if (not _token(target.get("entity")) or not _token(target.get("property"))
                or "value" not in target or type(target["value"]) not in (int,bool,str,type(None))
                or target.get("polarity","positive") not in ("positive","negative")):
            _fail("D13 independent goals need actual operative propositions")
        targets.append((target["entity"],target["property"],type(target["value"]),target["value"],target.get("polarity","positive")))
    if targets[0] == targets[1]:
        _fail("D13 rival goal must differ semantically rather than merely by ID")
    scene = final_events[evidence["scene"]]
    selected_scene = next(item for item in planned if isinstance(item,dict) and item.get("id") == evidence["scene"])
    if (scene.get("viewpoint") != evidence["engineer"] or selected_scene.get("viewpoint") != evidence["engineer"]
            or not sees(scene,evidence["engineer"],scene_time,include_participants=scene.get("viewpoints") is None)):
        _fail("D13 actual selected plan must choose an engineer-visible engineer viewpoint for this scene")

    # This is a comparator over the very final retained native parse and its
    # actual export, not an independent natural-language parsing oracle.
    text = body.get("text")
    duplex = body.get("duplexSemantics")
    semantic = duplex.get("semantic") if isinstance(duplex,dict) else None
    readings = semantic.get("readings") if isinstance(semantic,dict) else None
    if (not isinstance(text,str) or not text or not isinstance(duplex,dict) or duplex.get("text") != text
            or not isinstance(readings,list) or not 1 <= len(readings) <= evidence["maximumReadings"]
            or semantic.get("compatible") is not True or semantic.get("complete") is not True
            or duplex.get("canonicalAcceptance") is not False):
        _fail("D13 requires actual final source-grounded duplex observations of the exported narration")
    observed = 0
    for reading in readings:
        analysis = reading.get("reading") if isinstance(reading,dict) else None
        check = reading.get("check") if isinstance(reading,dict) else None
        clauses = analysis.get("clauses") if isinstance(analysis,dict) else None
        claims_checked = check.get("witnesses") if isinstance(check,dict) else None
        if (not isinstance(check,dict) or check.get("compatible") is not True or check.get("completeLiteralCoverage") is not True
                or reading.get("supportedInterpretation") is not True
                or not isinstance(claims_checked,list) or not 1 <= len(claims_checked) <= maximum-observed
                or not isinstance(clauses,list) or not 1 <= len(clauses) <= maximum-observed-len(claims_checked)):
            _fail("D13 focalization cannot use a partial or unsupported parse")
        observed += len(claims_checked)
        budget.charge(work=len(claims_checked))
        scene_spans = set()
        for witnessed in claims_checked:
            if not isinstance(witnessed,dict):
                _fail("D13 final parse retained a malformed native witness")
            claim,span = witnessed.get("claim"),witnessed.get("span")
            if (witnessed.get("status") == "supported" and witnessed.get("canonicalAcceptance") is False
                    and witnessed.get("support") == [evidence["scene"]] and isinstance(claim,dict)
                    and claim.get("kind") == "event" and claim.get("event") == evidence["scene"]
                    and claim.get("polarity") == "positive" and _minutes(claim.get("time")) == scene_time
                    and isinstance(span,dict) and type(span.get("start")) is int and type(span.get("end")) is int):
                scene_spans.add((span["start"],span["end"]))
        has_lived_scene = False
        for clause in clauses:
            observed += 1
            budget.charge(work=1)
            span = clause.get("span") if isinstance(clause,dict) else None
            claims = clause.get("claims") if isinstance(clause,dict) else None
            if (not isinstance(span,dict) or set(span) != {"start","end","text"}
                    or type(span["start"]) is not int or type(span["end"]) is not int
                    or not 0 <= span["start"] < span["end"] <= len(text)
                    or not isinstance(claims,list) or len(claims) > maximum-observed):
                _fail("D13 focalization parser span or claim escaped the exact bounded document")
            budget.charge(work=span["end"]-span["start"]+len(claims))
            with reserved(budget,4096+(span["end"]-span["start"])*4):
                if span["text"] != text[span["start"]:span["end"]]:
                    _fail("D13 focalization parser did not observe the literal exported text")
            observed += len(claims)
            if clause.get("commitment") != "asserted":
                continue
            for claim in claims:
                if not isinstance(claim,dict):
                    _fail("D13 focalized narration has a malformed native claim")
                if claim.get("kind") == "event" and claim.get("event") == evidence["scene"]:
                    if _minutes(claim.get("time")) != scene_time or claim.get("polarity") != "positive":
                        _fail("D13 actual narration changed the focal scene's story clock")
                    has_lived_scene |= (span["start"],span["end"]) in scene_spans
                premature_belief = claim.get("kind") == "belief" and claim.get("observer") == evidence["rival"] and clue(claim)
                premature_state = (claim.get("kind") == "state" and claim.get("entity") == evidence["rival"]
                    and clue(claim,evidence["rival"]))
                if (premature_belief or premature_state) and _minutes(claim.get("time")) <= scene_time:
                    _fail("D13 actual focalized narration asserted the rival knew the clue prematurely")
        if not has_lived_scene:
            _fail("D13 actual document must render the enrolled focal scene, not omit all scoped narrative")
    return {"observer":evidence["engineer"],"sceneEvent":evidence["scene"],"storyMinute":scene_time,
            "rivalKnowledgeSourceEvent":evidence["rivalLearns"],"rivalKnowledgeStoryMinute":16*60+28,
            "independentlyComparedNativeReadings":len(readings),"distinctRivalGoal":evidence["rivalGoal"],
            "independentNaturalLanguageParser":False}



def freeze_flashback(truth, inputs, budget):
    evidence = truth["flashback"]
    anchors = {truth["events"][role] for role in ("approach","ferry","retrieval")}
    if "focalization" in truth:
        anchors.add(truth["focalization"]["scene"])
    if (not isinstance(evidence,dict) or set(evidence) != {"anchor","maximumReadings","maximumClaims"}
            or not _token(evidence["anchor"]) or evidence["anchor"] not in anchors
            or type(evidence["maximumReadings"]) is not int or not 1 <= evidence["maximumReadings"] <= 256
            or type(evidence["maximumClaims"]) is not int or not 2 <= evidence["maximumClaims"] <= 65536):
        _fail("D13 flashback needs an independently enrolled anchor in the actual accepted branch")
    protected = inputs.get("protectedAssertions")
    if (not isinstance(protected,list) or not 1 <= len(protected) <= truth["bridge"]["maximumAssertions"]
            or not all(_token(identity) for identity in protected)
            or truth["bridge"]["closureAssertion"] not in protected):
        _fail("D13 flashback must keep the original closure assertion protected in actual production")
    budget.charge(work=len(protected))


def flashback_witness(body, truth, budget):
    """Observe inverse story-versus-document order using the actual final export parse."""
    evidence = truth["flashback"]
    closure,anchor = truth["events"]["closure"],evidence["anchor"]
    source,final = body.get("sourceMemory"),body.get("narrativeMemory")
    before = source.get("events") if isinstance(source,dict) else None
    after = final.get("events") if isinstance(final,dict) else None
    if (not isinstance(before,dict) or not isinstance(after,dict)
            or not isinstance(before.get(closure),dict) or before[closure].get("id") != closure
            or before[closure] != after.get(closure) or _minutes(before[closure].get("time")) != 16*60
            or not isinstance(after.get(anchor),dict) or after[anchor].get("id") != anchor):
        _fail("D13 flashback must preserve the exact original 16:00 closure event and actual anchor")
    closure_claim = truth["bridge"]["closureAssertion"]
    old_assertions,new_assertions = source.get("assertions"),final.get("assertions")
    if (not isinstance(old_assertions,dict) or not isinstance(new_assertions,dict)
            or not isinstance(old_assertions.get(closure_claim),dict)
            or old_assertions[closure_claim].get("source") != closure
            or old_assertions[closure_claim] != new_assertions.get(closure_claim)):
        _fail("D13 flashback changed or lost the independently enrolled original closure assertion")
    anchor_time = _minutes(after[anchor].get("time"))
    plan = body.get("plan")
    planned = plan.get("events") if isinstance(plan,dict) else None
    if (not isinstance(planned,list) or not 1 <= len(planned) <= truth["maximumEvents"]
            or not 16*60 < anchor_time <= 16*60+35):
        _fail("D13 flashback anchor must be a later event in the actual accepted story")
    budget.charge(work=len(planned))
    chosen = [event for event in planned if isinstance(event,dict) and event.get("id") == anchor]
    if len(chosen) != 1 or _minutes(chosen[0].get("time")) != anchor_time:
        _fail("D13 opening anchor does not match the retained story clock")

    text = body.get("text")
    duplex = body.get("duplexSemantics")
    semantic = duplex.get("semantic") if isinstance(duplex,dict) else None
    readings = semantic.get("readings") if isinstance(semantic,dict) else None
    if (not isinstance(text,str) or not text or not isinstance(duplex,dict) or duplex.get("text") != text
            or duplex.get("canonicalAcceptance") is not False or not isinstance(readings,list)
            or not 1 <= len(readings) <= evidence["maximumReadings"]
            or semantic.get("compatible") is not True or semantic.get("complete") is not True):
        _fail("D13 flashback requires the complete actual final calibrated duplex reading")
    visited = 0
    for reading in readings:
        check = reading.get("check") if isinstance(reading,dict) else None
        witnesses = check.get("witnesses") if isinstance(check,dict) else None
        if (not isinstance(witnesses,list) or not 2 <= len(witnesses) <= evidence["maximumClaims"]-visited
                or check.get("compatible") is not True or check.get("completeLiteralCoverage") is not True
                or reading.get("supportedInterpretation") is not True):
            _fail("D13 flashback escaped the exact bounded, compatible native witness roster")
        visited += len(witnesses)
        budget.charge(work=len(witnesses))
        earliest_anchor_end,latest_closure_start = None,None
        for witness in witnesses:
            if not isinstance(witness,dict):
                _fail("D13 flashback native witness is malformed")
            claim = witness.get("claim")
            if not isinstance(claim,dict) or claim.get("kind") != "event" or claim.get("event") not in (anchor,closure):
                continue
            if witness.get("status") != "supported" or witness.get("canonicalAcceptance") is not False:
                continue
            event,span = claim["event"],witness.get("span")
            expected = 16*60 if event == closure else anchor_time
            if (claim.get("polarity") != "positive" or witness.get("support") != [event]
                    or _minutes(claim.get("time")) != expected
                    or not isinstance(span,dict) or set(span) != {"start","end","text"}
                    or type(span["start"]) is not int or type(span["end"]) is not int
                    or not 0 <= span["start"] < span["end"] <= len(text)):
                _fail("D13 flashback changed a story clock or substituted an unbound literal span")
            extent = span["end"]-span["start"]
            budget.charge(work=extent)
            with reserved(budget,4096+extent*4):
                if span["text"] != text[span["start"]:span["end"]]:
                    _fail("D13 flashback witness refers to a different document")
            if event == anchor:
                earliest_anchor_end = min(earliest_anchor_end, span["end"]) if earliest_anchor_end is not None else span["end"]
            else:
                latest_closure_start = max(latest_closure_start,span["start"]) if latest_closure_start is not None else span["start"]
        if earliest_anchor_end is None or latest_closure_start is None or earliest_anchor_end > latest_closure_start:
            _fail("D13 actual exported discourse must return to the 16:00 closing signal after the later anchor")
    return {"closureEvent":closure,"closureStoryMinute":16*60,"anchorEvent":anchor,
            "anchorStoryMinute":{"numerator":anchor_time.numerator,"denominator":anchor_time.denominator},
            "nativeReadingsIndependentlyCompared":len(readings),"inverseStoryAndDocumentOrderObserved":True,
            "independentNaturalLanguageParser":False,"separateRevisionEquivalenceEstablished":False}


def _read_actual(state, route, step, literal, budget):
    """Use the dispatched interpretation, never a reader envelope supplied by the producer."""
    from .native_experiments import resolve_observed
    from .ownership import inventory
    reader = route["reader"]
    row = state.get("steps", {}).get(step["id"], {})
    proof, value = row.get("observation", {}), row.get("result")
    pin = {key: reader[key] for key in ("namespace", "revision")}
    if (state.get("files", {}).get(reader["file"]) != {**pin, "profile": "E07"}
            or not isinstance(value, dict) or not isinstance(proof, dict)
            or any(value.get(key) != reader[key] for key in ("namespace", "revision", "mechanism"))
            or proof.get("nativeRequestMethod") != "nativeInvoke" or proof.get("actualNativeDispatch") is not True
            or proof.get("sourceNamespace") != reader["namespace"] or proof.get("sourceRevision") != reader["revision"]
            or proof.get("nativeOperation") != reader["operation"] or not proof.get("nativeReceipt")
            or proof["nativeReceipt"] != value.get("receipt")):
        _fail("D13 independent interpretation lacks its own actual pinned invocation")
    body = value.get("result")
    size = sum(inventory(value).values()) + len(literal) * 4
    with reserved(budget, size * 3 + 4096):
        budget.charge(work=size)
        if (not isinstance(body, dict) or body.get("canonicalWrite") is not False
                or body.get("executedRequestedOperation") is not False
                or body.get("literalSha256") != sha256(literal.encode("utf-8")).hexdigest()
                or proof.get("resultDigest") != digest(value)):
            _fail("D13 retained interpretation substituted its literal, dispatch or read-only scope")
        receipt = digest(proof["nativeReceipt"])
    memory = state["steps"][route["step"]]["result"]["result"]["objects"][1]["payload"]["narrativeMemory"]
    size = sum(inventory((memory, step["request"])).values()) + len(literal) * 4
    with reserved(budget, size * 5 + 4096):
        budget.charge(work=size)
        request = resolve_observed(step["request"], state["steps"], budget)
        if request["inputs"]["originalText"] != literal or proof.get("requestDigest") != digest(request):
            _fail("D13 reader did not receive the actual document and the same story world")
    # The semantic evaluator requires a stable receipt key. The original
    # complete host receipt remains in the retained native trial.
    return {**pin, "mechanism": reader["mechanism"], "receipt": receipt, "result": body}


def _challenge(observation, route, budget):
    result = observation["result"]
    interpretation = result.get("interpretation", {})
    readings = interpretation.get("readings")
    scope = route["truth"]["focalization"]
    if (result.get("status") != "insufficient-compatible-evidence"
            or interpretation.get("complete") is not True or interpretation.get("compatible") is not False
            or not isinstance(readings, list) or not 1 <= len(readings) <= scope["maximumReadings"]):
        _fail("D13 before/sight counterexample has no independently rejected grounded reading")
    def normalize(claim):
        if not isinstance(claim, dict):
            _fail("D13 independent reader returned an untyped claim")
        item = {key: value for key, value in claim.items() if key != "reference"}
        if "participants" in item:
            if not isinstance(item["participants"], list) or not all(_token(v) for v in item["participants"]):
                _fail("D13 malformed participant scope")
            item["participants"] = sorted(set(item["participants"]))
        return digest(item)
    excluded = {normalize(row["claim"]) for row in route["narration"]["forbiddenCommitments"]}
    remaining = scope["maximumClaims"]
    for row in readings:
        check = row.get("check", {})
        errors = check.get("counterexamples")
        if (row.get("supportedInterpretation") is not True or check.get("completeLiteralCoverage") is not True
                or check.get("compatible") is not False or not isinstance(errors, list) or not 1 <= len(errors) <= remaining):
            _fail("D13 cannot use a partial, unsupported or ambiguous contrast reading")
        remaining -= len(errors)
        budget.charge(work=len(errors))
        if not any(isinstance(item, dict) and item.get("code") in {"unsupported-native-state", "unsupported-native-event"}
                   and normalize(item.get("claim")) in excluded for item in errors):
            _fail("D13 rejection was not the independently excluded sight assertion")


def observe_trial(outcome, route, budget):
    state = outcome.native_state
    truth = route["truth"]
    namespace, revision = truth["namespace"], truth["revision"]
    file = state.get("files", {}).get(route["producer"])
    row = state.get("steps", {}).get(route["step"], {})
    result, proof = row.get("result"), row.get("observation")
    if (file != {"namespace":namespace,"revision":revision,"profile":"E07"}
            or not isinstance(result,dict) or not isinstance(proof,dict)
            or proof.get("actualNativeDispatch") is not True
            or proof.get("nativeOperation") != route["method"]
            or proof.get("sourceNamespace") != namespace or proof.get("sourceRevision") != revision
            or proof.get("requestDigest") != route["requestDigest"]):
        _fail("D13 actual production does not match the independently frozen Writer")
    # Keep hashing work proportional to the bounded actual native observation,
    # including both semantic tables and the native codec octets.
    from .ownership import inventory
    size = sum(inventory(result).values())
    with reserved(budget, size*3+4096):
        budget.charge(work=size)
        if proof.get("resultDigest") != digest(result):
            _fail("D13 retained E07 result differs from the actual native dispatch")
    value = result.get("result")
    if not isinstance(value,dict) or value.get("state") != "unaccepted-candidate":
        _fail("D13 requires the actual ordinary owned E07 result")
    objects, artifacts, output = (value.get(key) for key in ("objects","artifacts","outputs"))
    if (not isinstance(objects,list) or len(objects)!=2 or not all(isinstance(item,dict) for item in objects)
            or not isinstance(artifacts,list) or len(artifacts)!=1 or not isinstance(artifacts[0],dict)
            or not isinstance(output,list) or len(output)!=1):
        _fail("D13 production must expose its exact native construction and document")
    body = next((item.get("payload") for item in objects if item.get("type") == "owned:E07-construction"
                 and item.get("id") == value.get("construction")),None)
    shown = next((item.get("payload") for item in objects if item.get("type") == "media:text"
                  and item.get("id") == output[0]),None)
    art = artifacts[0]
    exports = shown.get("exports") if isinstance(shown, dict) else None
    document = outcome.outputs.get(route["artifact"])
    mime = MIME[route["format"]]
    if (not isinstance(body,dict) or not isinstance(shown,dict) or not _token(art.get("id"))
            or shown.get("construction") != value.get("construction") or art.get("construction") != value.get("construction")
            or shown.get("resource") != art["id"] or not isinstance(exports,list) or len(exports)!=1
            or not isinstance(exports[0],dict) or exports[0].get("format") != route["format"]
            or exports[0].get("resource") != art["id"] or exports[0].get("filename") != art.get("filename")
            or not isinstance(shown.get("text"),str) or not shown["text"] or shown["text"] != body.get("text")
            or document is None or document.identity != route["artifact"]
            or document.resource is not None or document.media_type != mime or art.get("mime") != mime
            or (document.namespace,document.revision) != (namespace,revision)
            or not 0 < document.size <= route["maximumBytes"] or document.sha256 != art.get("sha256")):
        _fail("D13 retained bytes are not the conventional output of the observed native plan")
    with reserved(budget,len(shown["text"])*4+4096):
        raw_text = shown["text"].encode("utf-8")
        budget.charge(work=len(raw_text))
        text_bytes, text_hash = len(raw_text), sha256(raw_text).hexdigest()
    with outcome.sources.read(document,budget) as raw:
        decoded = independently_observe_text(raw,mime,
            {"text":shown["text"],"textBytes":text_bytes,"textSha256":text_hash},budget)
        if decoded["rawSha256"] != document.sha256 or decoded["rawBytes"] != document.size:
            _fail("D13 independent reader returned another conventional document")
    with reserved(budget,4096+truth["maximumEvents"]*512+truth["maximumEdges"]*32):
        clock = independent_clock(body,truth,budget)
        failed_bridge = bridge_rejection(body,truth,budget)
    observed = {"schema":SCHEMA,"document":decoded,"storyClock":clock,"bridgeRejection":failed_bridge,"namespace":namespace,"revision":revision,
                "originalAcceptedBranchOnly":True,"licensedNarrationEstablished":False,"qualityEstablished":False}
    if "change" in route:
        observed["changedClueNegativeBranch"] = observe_changed_clue(state,body,route,budget)
    if "focalization" in truth:
        with reserved(budget,32768+truth["focalization"]["maximumClaims"]*192):
            observed["focalization"] = focalization_witness(body,truth,budget)
    if "flashback" in truth:
        with reserved(budget,4096+truth["maximumEvents"]*32):
            observed["flashback"] = flashback_witness(body,truth,budget)
    if route.get("technical"):
        before = state.get("receiversBefore")
        changed = observed["changedClueNegativeBranch"]
        later = changed.get("laterDeparture")
        if (not isinstance(before, dict) or set(before) != {route["producer"], route["reader"]["file"]}
                or before != state.get("receiversAfter")
                or not isinstance(later, dict) or later.get("actualNativeFeasibleAlternative") is not True
                or failed_bridge.get("actualAttemptRejectionEstablished") is not True):
            _fail("D13 needs immutable sources, actual bridge rejection and a feasible independently checked later ferry")
        actual, contrast = route["readSteps"]
        reread = _read_actual(state, route, actual, shown["text"], budget)
        rejected = _read_actual(state, route, contrast, BEFORE, budget)
        with reserved(budget, 4096 + truth["focalization"]["maximumClaims"] * 512):
            _challenge(rejected, route, budget)
        observed.update(engineer_timeline_minutes=clock["engineerTimelineMinutes"],
                        rival_knowledge_minutes=[observed["focalization"]["rivalKnowledgeStoryMinute"]],
                        changed_clue_earliest_finish_minutes=[later["retrievalCompleteMinutes"]],
                        independentReading={"text": shown["text"], "observer": reread},
                        unsupportedBeforeRejected=True, contrastReceipt=rejected["receipt"])
        # Positive licensing remains for the separately signed commitments
        # evaluator. Producing a document or reading it is never its own verdict.
    return observed
