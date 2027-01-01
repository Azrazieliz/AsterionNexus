"""One signed Methodology construction, with native validation and recovery.

This path is expressly chosen by the file's integration policy. It performs
all declared concept, control, construction, validation and producer calls;
it does not require the unrelated character-diversity archive or invent a
counterfactual statistical witness. Old experimental methodologies keep their
original exact programs and population semantics.
"""
from copy import deepcopy
from .knowledge_providers import (
    C, V, I, G, Q, R, L, T, At, List, Map, Filter, Fold, Len, Merge, Concat, Both,
    Require, Obj, Program, fail, Range, Z, methodology_control_entries,
    methodology_literal_bindings, native_request_scope,
)


def direct_population_methodology(methodology):
    return methodology.get("integration", {}).get("mode") == "authored-validation-population"


def direct_methodology(methodology):
    population = direct_population_methodology(methodology)
    if methodology.get("integration", {}).get("mode") != "authored-validation" and not population:
        return False
    policy = methodology.get("selectionPolicy", {})
    default = policy.get("defaultPopulation", 1)
    fixed = policy.get("fixedCount")
    if ((not population and (fixed != 1 or default != 1)) or
            type(default) is not int or default < 1 or
            fixed is not None and (type(fixed) is not int or fixed < 1 or fixed != default) or
            policy.get("maximumRepairs", 0) != 0 or policy.get("phaseOnePopulation") is not None or
            methodology.get("archiveSearch") is not None):
        fail("conflicting_direct_methodology", "Direct construction uses authored validation, without a population archive or automatic competition")
    integration = methodology["integration"]
    if any(field in integration for field in ("statisticPath", "minimumEffect", "minimumMixedInteraction", "effectPredicate", "interactionMeasurements")):
        fail("conflicting_direct_methodology", "A full intervention study cannot use the single authored-validation mode")
    if policy.get("selectionOnly") is True and methodology.get("controls"):
        fail("conflicting_selection_only_methodology", "A selection-only Methodology cannot define creative scores")
    joint = integration.get("jointPredicate")
    if joint is not None and (not isinstance(joint, dict) or not joint.get("op") or joint["op"] == "const"):
        fail("invalid_direct_methodology_predicate", "A declared joint predicate must inspect actual native data")
    return True


def compile_direct_integration(methodology):
    """The documented ABI reports only the exact performed validation.

    This is not a statistical nonfactorisation test. The complete construction
    and authentic native validation are retained, and artistic quality remains
    independently unqualified.
    """
    assert direct_methodology(methodology)
    policy = methodology["integration"]
    rows = I("/counterfactuals")
    row = V("row")
    exact = Both(Q("eq", G(row, "/scope", C(None)), C("all-selected-concepts")),
        Q("eq", G(row, "/active"), I("/requiredConcepts")),
        Q("eq", G(row, "/native"), I("/native")), Q("ne", I("/native"), C(None)),
        Q("eq", G(row, "/state"), C("constructed")),
        Q("eq", G(row, "/subsetValidation/valid", C(None)), C(True)),
        Q("eq", G(row, "/fullConjunctionValidation"), G(row, "/subsetValidation")),
        Q("ne", G(row, "/receipt", C(None)), C(None)),
        Q("gt", Len(G(row, "/verificationReceipts", C([]))), C(0)))
    joint = policy.get("jointPredicate")
    # A missing optional joint predicate is not a performed predicate.
    check = joint if joint is not None else C(True)
    return Program(Require(Q("eq", Len(rows), C(1)), L([("row", At(rows, C(0))),
        ("exact", exact), ("joint", T(V("exact"), check, C(False)))],
        R(valid=Both(V("exact"), Q("eq", V("joint"), C(True))), effects=C([]), mixedInteraction=C(None),
          jointWitness=R(scope=C("authored-full-construction-validation"), declaredPredicate=C(joint is not None),
              result=V("joint") if joint is not None else C(None), fullConstructionIntegrity=V("exact"), independentlyAccepted=C(False)),
          interactionSpectrum=C(None), counterfactuals=rows, incompleteCounterfactuals=C([]),
          allSubsetsResolved=C(False), counterfactualIntegrity=C(False), properSubsetExclusions=C([]),
          variableDiscovery=R(performed=C(False), reason=C("not-declared-by-this-methodology")),
          independentArtisticEvaluation=C("required"))), "exact-one-authored-construction"), deepcopy(policy.get("functions", {})))


def _stages(methodology, operation_ids):
    assert direct_methodology(methodology)
    population = direct_population_methodology(methodology)
    from .knowledge_methodology_concepts import selection_inputs
    def invoke(operation, inputs):
        # Bind the actual input once. Repeating the entire authored input AST
        # in both seed fallbacks needlessly expands the signed closure and
        # reconstructs the same large native context at each invocation.
        bound = V("directCallInputs")
        return L([("directCallInputs", inputs)], {"op": "native.invoke", "request": R(operation=C(operation_ids[operation]), revision=C("self"), inputs=bound,
            seed={"op": "digest", "domain": "Methodology-native-call-seed/v1", "bytes": True,
                "value": R(operation=C(operation_ids[operation]), seed=G(bound, "/state/seed", G(bound, "/seed", I("/seed"))))})})
    state = V("state")
    def move(**fields): return Merge(state, R(**fields))
    def stop(reason, **fields): return move(phase=C("finished"), terminal=C(True), reason=C(reason), **fields)
    index = G(state, "/index") if population else C(0)
    def journal(kind, **fields):
        return Concat(G(state, "/journal"), List(R(kind=C(kind), **({"candidateIndex":index} if population else {}), **fields)))
    initial = R(phase=C("select"), terminal=C(False), reason=C(None), selection=C(None), controls=C(None),
        bindings=C([]), candidate=C(None), validation=C(None), outputs=C([]), journal=C([]))
    if population:
        initial = Merge(initial, R(index=C(0), population=C([]), failures=C([])))
    def advance(record, *, produced=False, failure=None, event):
        if not population:
            raise AssertionError("independent population continuation")
        # A terminal candidate advances its own frozen index; no all-population
        # competition, retry, redraw or selection changes. Failed attempts also
        # retain their actual reason and do not masquerade as produced outputs.
        next_index = Z("add", index, C(1))
        failures = G(state, "/failures") if produced else Concat(G(state, "/failures"),List(R(index=index, reason=C(failure), evidence=record)))
        return move(phase=T(Q("eq", next_index, I("/count")), C("finished"), C("construct")),
            index=next_index, terminal=Q("eq",next_index,I("/count")),
            reason=C(None), bindings=C([]), candidate=C(None), validation=C(None),
            outputs=Concat(G(state,"/outputs"), List(R(index=index, production=V("production")))) if produced else G(state,"/outputs"),
            population=Concat(G(state,"/population"),List(record)) if produced else G(state,"/population"),
            failures=failures, journal=event)
    def rejected(reason, event, evidence=C(None), **fields):
        return advance(evidence, failure=reason, event=event) if population else stop(reason,journal=event,**fields)
    selection = L([("call", invoke("methodology.select", selection_inputs(methodology))), ("selection", G(V("call"), "/result"))],
        T(Both(Q("eq", G(V("selection"), "/state"), C("bound-selection")),
              Q("eq", Len(G(V("selection"), "/candidates")), I("/count") if population else C(1))),
            move(phase=C("controls"), selection=V("selection"), journal=journal("bound-selection", receipt=G(V("call"), "/receipt"))),
            stop("clarification-required", selection=V("selection"), validation=V("selection"),
                 journal=journal("selection-conflict", receipt=G(V("call"), "/receipt"), evidence=V("selection")))))
    controls = Map(methodology_control_entries(methodology), L([("call", invoke("methodology.controls", R(
        control=At(V("control"), C(0)), score=At(V("control"), C(1)))))],
        R(id=At(V("control"), C(0)), value=G(V("call"), "/result"), receipt=G(V("call"), "/receipt"))), "control")
    control_stage = L([("evaluated", controls)], move(phase=C("construct"),
        controls=Obj(Map(V("evaluated"), List(G(V("item"), "/id"), G(V("item"), "/value")))),
        journal=journal("native-controls-evaluated", controls=V("evaluated"))))
    selected = G(At(G(state, "/selection/candidates"), index), "/bindings")
    seed = R(seed=I("/seed"), candidate=index, repair=C(0))
    bindings = methodology_literal_bindings(invoke) if "methodology.literal" in operation_ids else Require(
        Q("eq", Len(Filter(V("bindings"), Q("ne", G(V("item"), "/native", C(None)), C(None)))), Len(V("bindings"))),
        V("bindings"), "all-selected-concepts-have-owned-native-fragments")
    from .knowledge_methodology_concepts import methodology_source_evidence
    from .knowledge_laboratory import REQUEST_INPUTS
    declared_parameters={}
    for parameter in methodology.get("laboratory",{}).get("parameterControls",[]):
        identity=parameter["id"]
        if identity in REQUEST_INPUTS or parameter.get("bindToConstruction") is not True:continue
        value=G(I(""),"/"+identity,C(parameter["default"]))
        kind=parameter["type"]
        if kind=="choice":
            value=Require(Q("in",value,C([row["value"] for row in parameter["options"]])),value,"authored-parameter-choice")
        elif kind in ("integer","number"):
            bounds=[]
            if "minimum" in parameter:bounds.append(Q("ge",value,C(parameter["minimum"])))
            if "maximum" in parameter:bounds.append(Q("le",value,C(parameter["maximum"])))
            if bounds:value=Require(Both(*bounds),value,"authored-parameter-extent")
        declared_parameters[identity]=value
    native_context = Merge(I("/context"), R(sourceEvidence=methodology_source_evidence(methodology), instruction=I("/instruction"), selectedBindings=V("bindings"), controls=G(state, "/controls"),
        seed=seed, frozenSlots=Map(V("bindings"), G(V("item"), "/slot")), previousNative=C(None), counterexamples=C([]),
        variationScope=C(methodology["selectionPolicy"].get("variationScope", "owned-native-construction"))))
    if declared_parameters:native_context=Merge(native_context,R(authoredParameters=R(**declared_parameters)))
    # History is exact previous native designs, never a scalar score, preset
    # archetype or selected winner. File-owned authoring rules may inspect it.
    history = Map(G(state,"/population"),R(index=G(V("item"),"/index"),native=G(V("item"),"/native")))
    if population:
        native_context = Merge(native_context,R(populationHistory=history))
    def validation_context(bindings):
        context=Merge(I("/context"), R(bindings=bindings, controls=G(state, "/controls"),
            intervention=R(scope=C("all-selected-concepts"), required=Map(bindings, G(V("item"), "/identity")),
                active=Map(bindings, G(V("item"), "/identity")), seed=seed)))
        return Merge(context,R(populationHistory=history)) if population else context
    if methodology.get("writtenPolicy", {}).get("schema") in ("asterion.written-method-rules/4", "asterion.written-method-rules/5", "asterion.written-method-rules/6"):
        native_context = Merge(native_context, R(writtenCase=validation_context(V("bindings"))))
    construct = L([("candidateIndex", index), ("bindings", selected), ("bindings", bindings),
        ("call", invoke("methodology.construct", R(state=native_context))), ("native", G(V("call"), "/result/native", C(None)))],
        T(Both(Q("ne", V("native"), C(None)), Q("ne", G(V("call"), "/receipt", C(None)), C(None)),
            Q("eq", G(V("call"), "/result/receiverModified", C(None)), C(False))),
            move(phase=C("validate"), bindings=V("bindings"), candidate=R(index=index, native=V("native"), bindings=V("bindings"),
                controls=G(state, "/controls"), seed=seed, constructionReceipt=G(V("call"), "/receipt")),
                journal=journal("native-construction", receipt=G(V("call"), "/receipt"))),
            rejected("native-construction-unavailable", journal("native-construction-rejected", result=G(V("call"), "/result")),
                G(V("call"),"/result"), bindings=V("bindings"))))
    candidate = G(state, "/candidate")
    validate = L([("call", invoke("methodology.validate", R(native=G(candidate, "/native"), context=validation_context(G(state, "/bindings"))))),
        ("validation", G(V("call"), "/result")), ("candidate", Merge(candidate, R(validation=V("validation"), validationReceipt=G(V("call"), "/receipt"))))],
        T(Both(Q("eq", G(V("validation"), "/valid"), C(True)), Q("ne", G(V("call"), "/receipt", C(None)), C(None))),
            move(phase=C("integrate"), candidate=V("candidate"), validation=V("validation"), journal=journal("authored-rules-validated", receipt=G(V("call"), "/receipt"))),
            rejected("native-construction-rejected",journal("authored-rules-rejected", receipt=G(V("call"), "/receipt")),
                V("candidate"), candidate=V("candidate"), validation=V("validation"))))
    concepts = Map(G(state, "/bindings"), G(V("item"), "/identity"))
    observed = R(scope=C("all-selected-concepts"), active=concepts, native=G(candidate, "/native"), seed=seed, state=C("constructed"),
        receipt=G(candidate, "/constructionReceipt"), subsetValidation=G(candidate, "/validation"),
        fullConjunctionValidation=G(candidate, "/validation"), verificationReceipts=List(G(candidate, "/validationReceipt")))
    integrate = L([("call", invoke("methodology.integration", R(native=G(candidate, "/native"), counterfactuals=List(observed), requiredConcepts=concepts))),
        ("integration", G(V("call"), "/result")), ("candidate", Merge(candidate, R(integrationEvidence=V("integration"), integrationReceipt=G(V("call"), "/receipt"))))],
        T(Both(Q("eq", G(V("integration"), "/valid"), C(True)), Q("ne", G(V("call"), "/receipt", C(None)), C(None))),
            move(phase=C("realize"), candidate=V("candidate"), validation=R(state=C("native-predicates-satisfied"),
                authored=G(candidate, "/validation"), integration=V("integration"), accepted=C(False)),
                journal=journal("authored-full-construction-validated", receipt=G(V("call"), "/receipt"))),
            rejected("native-integration-rejected",journal("native-integration-rejected", receipt=G(V("call"), "/receipt")),
                V("candidate"), candidate=V("candidate"), validation=V("integration"))))
    producer = I("/producer")
    production_inputs = Merge(G(producer, "/inputs"), Obj(List(List(G(producer, "/constructionRole"),
        R(native=G(candidate, "/native"), constraints=G(candidate, "/validation"), integration=G(candidate, "/integrationEvidence"),
          source=R(authority=C(methodology["authority"]), operation=C(operation_ids["methodology.construct"])),
          retainedBindings=G(candidate, "/bindings"))))), R(seed=seed, revision=G(producer, "/revision"), instruction=I("/instruction")))
    original_alternative=methodology.get("sourceRequirements",{}).get("originalAlternative")
    if original_alternative:
        role=original_alternative["inputRole"]
        # The exact observed input is forwarded to the producing executable.
        # It is never inferred from a title, a thumbnail or a missing file.
        original=G(I(""),"/nativeInputs/"+role,C([]))
        production_inputs=T(Q("eq",Len(original),C(1)),Merge(production_inputs,R(nativeInputs=R(**{role:original}))),production_inputs)
    produce = {"op": "native.invoke", "request": Merge(native_request_scope(producer), R(inputs=production_inputs,
        seed={"op": "digest", "domain": "Methodology-native-realization-seed/v1", "bytes": True, "value": seed}))}
    realize = L([("production", produce), ("result", G(V("production"), "/result", C(None)))],
        T(Both(Q("ne", V("result"), C(None)), Q("ne", G(V("production"), "/receipt", C(None)), C(None)),
            Q("gt", Len(Concat(G(V("result"), "/objects", C([])), G(V("result"), "/artifacts", C([])))), C(0))),
            advance(candidate, produced=True, event=journal("native-design-realized", receipt=G(V("production"), "/receipt"))) if population else
                move(phase=C("finished"), terminal=C(True), outputs=List(R(index=C(0), production=V("production"))),
                 journal=journal("native-design-realized", receipt=G(V("production"), "/receipt"))),
            rejected("native-realization-unavailable",journal("native-realization-unavailable", receipt=G(V("production"), "/receipt", C(None))),candidate)))
    dispatch = Require(C(False), C(None), "recognized-authenticated-direct-construction-phase")
    for phase, expression in reversed(list({"select":selection,"controls":control_stage,"construct":construct,
        "validate":validate,"integrate":integrate,"realize":realize,"finished":state}.items())):
        dispatch = T(Q("eq", G(state, "/phase"), C(phase)), expression, dispatch)
    return initial, dispatch


def _output(state, *, task=False, population=False):
    complete = Q("eq", Len(G(state, "/outputs")), I("/count"))
    status = T(complete, C("constructed-native-population"), C("incomplete-native-population")) if population else C("constructed-native-population")
    validation = G(state, "/validation")
    if population:
        validation=T(Q("ne", G(state, "/reason"), C(None)), validation,
            R(state=T(complete,C("native-predicates-satisfied"),C("incomplete")),failures=G(state,"/failures"),accepted=C(False),artisticDifferentiation=C("independent-evaluation-required")))
    result = R(state=T(Q("ne", G(state, "/reason"), C(None)), G(state, "/reason"),
        T(G(state, "/terminal"), status, C("experiment-in-progress"))),
        population=G(state, "/population") if population else T(Q("ne", G(state, "/candidate"), C(None)), List(G(state, "/candidate")), C([])),
        validation=validation, outputs=G(state, "/outputs"), journal=G(state, "/journal"),
        receiverModified=C(False), empiricalAcceptance=C("pending-independent-finished-work-evaluation"))
    if task:
        result = Merge(result, R(canonicalMutation=C(False), phase=G(state, "/phase"), selections=G(state, "/selection"), repair=C(0)))
    return result


def direct_count_constraint(methodology):
    policy=methodology["selectionPolicy"]
    fixed=policy.get("fixedCount")
    count=Q("eq", I("/count"), C(fixed)) if fixed is not None else Q("gt",I("/count"),C(0))
    if policy.get("allowedCounts") is not None:
        count=Both(count,Q("in",I("/count"),C(policy["allowedCounts"])))
    if policy.get("selectionOnly") is True:
        return Both(count,Q("eq",I("/instruction"),C("")),Q("eq",I("/controls"),C({})))
    return count


def compile_direct_production(methodology, operation_ids):
    initial, step = _stages(methodology, operation_ids)
    population = direct_population_methodology(methodology)
    # The task form performs exactly one stage at each authenticated
    # checkpoint. The ordinary form shares the same dispatch and admits
    # enough stages for all frozen selections (two setup + four per output).
    steps=Range(C(0),Z("add",C(2),Z("mul",I("/count"),C(4)))) if population else C([0,1,2,3,4,5])
    return Program(Require(Both(direct_count_constraint(methodology), Q("eq", I("/maximumRepairs"), C(0))),
        L([("final", Fold(steps, initial, L([("state", V("acc"))], step)))],
            _output(V("final"), population=population)), "authored-construction-no-population-repair"))


def compile_direct_task(methodology, operation_ids, profile_id, task_operation):
    from .knowledge_methodology import task_inputs
    initial, dispatch = _stages(methodology, operation_ids)
    population = direct_population_methodology(methodology)
    # The exact signed operative source is checked below. Digest that
    # admitted native source once alongside the captured request, rather
    # than embedding a second complete taxonomy within each pin use.
    # The task already pins its exact signed revision, operation and request.
    # Hash that authenticated source identity rather than copying and hashing
    # the complete (potentially large) taxonomy again every processing slice.
    pin = {"op":"digest", "domain":"owned-direct-Methodology/v2", "value":R(profile=C(profile_id),
        revision=G(V("taskContext"), "/entry/revision"), request=I(""))}
    profile_page={"op":"native.query", "request":R(operation=C("get"), kind=C("objects"), revision=C("self"),
        id=C(profile_id), pointer=C("/payload/data/methodology"), limit=C(1))}
    owned_methodology=L([("profilePage", profile_page)], Require(Both(Q("eq", Len(G(V("profilePage"), "/records")), C(1)),
        Q("eq", G(At(G(V("profilePage"), "/records"), C(0)), "/id"), C(profile_id)),
        Q("eq", G(At(G(V("profilePage"), "/records"), C(0)), "/present"), C(True))),
        G(At(G(V("profilePage"), "/records"), C(0)), "/value"), "owned-profile-domain-must-resolve"))
    # The provider may bind additional assertion/relation identities after
    # lowering. Check every operative authored field, not unrelated catalogue
    # materialization metadata. The host also pins the exact package revision.
    source_fields = ("authority", "taxonomy", "controls", "selectionPolicy", "invariants", "integration",
        "roleFitting", "specialistConstructionOperation", "writtenPolicy", "laboratory", "archiveSearch")
    exact = Both(*[Q("eq", G(V("methodology"), "/" + name, C(None)), C(methodology.get(name))) for name in source_fields])
    continuation = R(protocol=C("asterion.direct-methodology/1"), context=V("contextPin"), state=V("next"))
    body = Require(Both(direct_count_constraint(methodology), Q("eq", I("/maximumRepairs"), C(0)), Q("gt", I("/maximumStageSteps"), C(0))),
        L([("methodology", owned_methodology), ("contextPin", pin),
            ("retained", T(Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0)), C(None), G(V("taskContext"), "/continuation"))),
            ("state", T(Q("eq", V("retained"), C(None)), initial,
                Require(Both(Q("eq", G(V("retained"), "/protocol"), C("asterion.direct-methodology/1")), Q("eq", G(V("retained"), "/context"), V("contextPin"))),
                    G(V("retained"), "/state"), "pinned-direct-Methodology-context"))),
            ("next", Require(exact, dispatch, "exact-owned-direct-Methodology"))],
            R(protocol=C("asterion.continuation/1"), status=T(G(V("next"), "/terminal"), C("completed"), C("yielded")),
                phase=G(V("next"), "/phase"), nativeState=T(G(V("next"), "/terminal"), _output(V("next"), task=True, population=population),
                    R(state=C("experiment-in-progress"), phase=G(V("next"), "/phase"), population=C([]), outputs=C([]),
                      selectedCount=Len(G(V("next"), "/selection/selections", C([]))),
                      **({"completedCount":Len(G(V("next"),"/outputs")),"attemptedCount":G(V("next"),"/index")} if population else {}),
                      receiverModified=C(False),
                      canonicalMutation=C(False), empiricalAcceptance=C("pending-independent-finished-work-evaluation"))),
                continuation=T(G(V("next"), "/terminal"), C(None), continuation),
                retainedArtifacts=Map(G(V("taskContext"), "/artifacts/artifacts"), G(V("item"), "/artifact")))), "direct-Methodology-work-grant")
    program = task_inputs(Program(body))
    program["body"] = L([("taskContext", {"op":"native.query", "request":C({"operation":"taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")),
            Q("eq", G(V("taskContext"), "/authenticated"), C(True)), Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation)),
            Q("eq", G(V("taskContext"), "/request"), I("/request"))), program["body"], "live-host-authenticated-direct-Methodology"))
    return program
