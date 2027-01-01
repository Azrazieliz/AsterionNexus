"""Checkpointed, file-owned Methodology construction and experimentation.

Every stage operates on the same captured instruction, controls, selections,
seed, Methodology revision and receiver. Checkpoints retain actual native
counterfactuals, fitted role frontiers, population failures and produced media.
They are read through the scheduler's live capability, never accepted from an
ordinary request. Artistic acceptance remains a separate independent judgment.
"""
from __future__ import annotations

from .knowledge_providers import (
    C, V, I, G, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len, Merge,
    Concat, Both, Either, Require, Range, Entries, Obj, Program,
    methodology_control_entries, methodology_literal_bindings, native_request_scope, owned_profile_domain,
)
from .knowledge_methodology import task_inputs


TASK_INPUTS = ["protocol", "request", "context", "task", "nativeState", "continuation", "streams", "artifacts", "operationSeed"]
TASK_OUTPUTS = ["protocol", "status", "phase", "nativeState", "continuation", "retainedArtifacts"]
REQUEST_INPUTS = ["instruction", "selections", "controls", "count", "context", "producer", "maximumRepairs", "seed", "maximumStageSteps"]
ROLE_OUTPUTS = ["native", "roleBindings", "fit", "state", "source", "canonicalMutation", "artisticAcceptance"]


def compile_laboratory(methodology, operation_ids, profile_id, task_operation, namespace=None):
    """Advance one real experiment boundary, retaining all completed work.

    A boundary is a selection, candidate binding, subset construction, bounded
    joint fit, native intervention test, whole-population comparison, or media
    realization. An interrupted native operation is retried from its preceding
    durable boundary with the same seed. No partial operation becomes a result.
    """
    from .knowledge_methodology_direct import direct_methodology, compile_direct_task
    if direct_methodology(methodology):
        return compile_direct_task(methodology, operation_ids, profile_id, task_operation)
    broad = methodology["selectionPolicy"].get("phaseOnePopulation") == 15
    def invoke(operation, inputs):
        if broad and operation == "methodology.population":
            inputs = Merge(inputs, R(comparisonHistory=Call("methodology.related-history")))
        # The portable ABI's random stream and the native construction seed
        # refer to the same frozen experiment. A new task stage or a different
        # subset must not silently change the constructor's random stream.
        seed = G(inputs, "/state/seed", G(inputs, "/seed", I("/seed")))
        return {"op": "native.invoke", "request": R(operation=C(operation_ids[operation]), revision=C("self"), inputs=inputs,
            seed={"op": "digest", "domain": "Methodology-native-call-seed/v1", "bytes": True,
                "value": R(operation=C(operation_ids[operation]), seed=seed)})}

    from .knowledge_methodology_archive import archive_functions
    functions = archive_functions(methodology, namespace, invoke, profile_id=profile_id)
    archive = lambda name, *args: Call("methodology.archive." + name, *args)

    def changed(**fields):
        return Merge(V("search"), R(**fields))

    def event(kind, **fields):
        return R(kind=C(kind), candidate=G(V("search"), "/current/index", C(None)),
            repair=G(V("search"), "/repair"), **fields)

    def journal(row):
        return Concat(G(V("search"), "/journal"), List(row))

    def stopped(reason, *, terminal=False, **fields):
        return changed(phase=C("finished" if terminal else "blocked"), terminal=C(terminal), stopReason=C(reason), **fields)

    def append_counterfactual(row):
        next_mask = Z("add", G(V("current"), "/mask"), C(1))
        if broad:
            # The full intervention arrives first. Retain its decision in
            # authenticated continuation state until mask 0..full-1 finish,
            # then restore the canonical lattice ordering exactly once.
            end = Z("sub", G(V("current"), "/subsetCount"), C(1))
            first = Q("eq", G(V("current"), "/mask"), end)
            last = Q("eq", next_mask, end)
            prior = G(V("current"), "/completeRow", C(None))
            rows = Concat(G(V("current"), "/counterfactuals"), List(V("finishedRow")))
            return L([("finishedRow", row)], changed(phase=T(last, C("finish-candidate"), C("construct-subset")),
                current=Merge(V("current"), R(mask=T(first, C(0), next_mask),
                    completeRow=T(first, V("finishedRow"), T(last, C(None), prior)),
                    counterfactuals=T(first, C([]), T(last, Concat(rows, List(prior)), rows)),
                    pendingRow=C(None), fitRequest=C(None), fitting=C(None), proposalReceipt=C(None),
                    proposedPreparation=C(None), fitReceipts=C([]), conceptMaterialization=C(None)))))
        return changed(phase=T(Q("eq", next_mask, G(V("current"), "/subsetCount")), C("finish-candidate"), C("construct-subset")),
            current=Merge(V("current"), R(mask=next_mask, counterfactuals=Concat(G(V("current"), "/counterfactuals"), List(row)),
                pendingRow=C(None), fitRequest=C(None), fitting=C(None), proposalReceipt=C(None), fitReceipts=C([]), conceptMaterialization=C(None))))

    context_digest = {"op": "digest", "domain": "owned-Methodology-laboratory/v1", "value": R(
        profile=C(profile_id), methodology=C(methodology), request=I(""))}
    source_fields = ["authority", "taxonomy", "selectionPolicy", "controls", "invariants", "integration", "differentiation", "archiveSearch"]
    if methodology.get("roleFitting") is not None:
        source_fields.append("roleFitting")
    if "specialistConstructionOperation" in methodology:
        source_fields.append("specialistConstructionOperation")
    current_source = Both(*[Q("eq", G(V("methodology"), "/" + name), C(methodology[name])) for name in source_fields])
    initial = R(phase=C("select"), terminal=C(False), stopReason=C(None), selection=C(None), controls=C(None),
        population=C([]), validation=C(None), repair=C(0), targetIndices=C([]), candidateCursor=C(0), current=C(None),
        outputIndex=C(0), outputs=C([]), journal=C([]), archive=archive("initial"), selectionSearch=C(None))

    controls = Map(methodology_control_entries(methodology), L([("call", invoke("methodology.controls", R(
        control=At(V("control"), C(0)), score=At(V("control"), C(1)))))],
        R(id=At(V("control"), C(0)), value=G(V("call"), "/result"), receipt=G(V("call"), "/receipt"))), "control")
    from .knowledge_methodology_concepts import selection_inputs
    selection = L([("call", invoke("methodology.select", selection_inputs(methodology))),
        ("selection", G(V("call"), "/result"))],
        T(Q("eq", G(V("selection"), "/state"), C("bound-selection")), L([("controls", controls)],
            changed(phase=C("begin-candidate"), selection=V("selection"), controls=Obj(Map(V("controls"), List(G(V("item"), "/id"), G(V("item"), "/value")))),
                targetIndices=Range(C(0), I("/count")), journal=journal(event("bound-selection", receipt=G(V("call"), "/receipt"), controls=V("controls"))))),
            stopped("clarification-required", terminal=True, selection=V("selection"), validation=V("selection"),
                journal=journal(event("selection-conflict", receipt=G(V("call"), "/receipt"), evidence=V("selection"))))))

    bound = methodology_literal_bindings(invoke)
    prior = T(Q("eq", G(V("search"), "/repair"), C(0)), C(None), At(G(V("search"), "/population"), V("candidateIndex")))
    candidate_bindings = T(Q("eq", V("prior"), C(None)),
        G(At(G(V("search"), "/selection/candidates"), V("candidateIndex")), "/bindings"), G(V("prior"), "/bindings"))
    reproduction_seed = R(seed=I("/seed"), candidate=V("candidateIndex"), repair=G(V("search"), "/repair"))
    empty_allocation = R(archive=G(V("search"), "/archive"), parent=C(None), donor=C(None), target=C(None))
    allocation = T(Q("eq", V("prior"), C(None)), empty_allocation,
        archive("allocate", G(V("search"), "/archive"), V("prior"), reproduction_seed))
    reproduction = T(Q("eq", V("prior"), C(None)), R(available=C(False), native=C(None), state=C("initial-owned-construction")),
        archive("reproduce", G(V("allocation"), "/parent"), G(V("allocation"), "/donor"), G(V("allocation"), "/target"),
            reproduction_seed, I("/context")))
    begin = L([("candidateIndex", At(G(V("search"), "/targetIndices"), G(V("search"), "/candidateCursor"))),
        ("prior", prior), ("bindings", candidate_bindings), ("bindings", bound),
        ("allocation", allocation), ("reproduction", reproduction)],
        T(Q("lt", Len(V("bindings")), C(64)), changed(phase=C("construct-subset"),
            archive=G(V("allocation"), "/archive"),
            current=R(index=V("candidateIndex"), bindings=V("bindings"), controls=G(V("search"), "/controls"),
                seed=R(seed=I("/seed"), candidate=V("candidateIndex"), repair=G(V("search"), "/repair")),
                previous=T(G(V("reproduction"), "/available"), G(V("reproduction"), "/native"), G(V("prior"), "/native", C(None))),
                reproduction=V("reproduction"),
                counterexamples=T(Q("eq", V("prior"), C(None)), C([]), R(population=G(V("search"), "/population"),
                    failures=G(V("search"), "/validation/failures"), archiveReproduction=V("reproduction"),
                    observedVariableFrontier=G(V("prior"), "/integrationEvidence/variableDiscovery", C(None)))),
                mask=Z("sub", Z("shl", C(1), Len(V("bindings"))), C(1)) if broad else C(0),
                subsetCount=Z("shl", C(1), Len(V("bindings"))), counterfactuals=C([]),
                pendingRow=C(None), fitRequest=C(None), fitting=C(None), proposalReceipt=C(None), fitReceipts=C([]), conceptMaterialization=C(None)),
            journal=journal(event("candidate-bindings-retained", index=V("candidateIndex"), bindings=V("bindings"), reproduction=V("reproduction")))),
            stopped("counterfactual-enumeration-resource-capacity", current=R(index=V("candidateIndex"), bindings=V("bindings")))))

    active = Filter(G(V("current"), "/bindings"), Q("ne", Z("and", G(V("current"), "/mask"), Z("shl", C(1), V("index"))), C(0)), "binding")
    subset_context = Merge(I("/context"), R(bindings=V("active"), controls=G(V("current"), "/controls"),
        intervention=R(required=Map(G(V("current"), "/bindings"), G(V("item"), "/identity")), active=Map(V("active"), G(V("item"), "/identity")),
            mask=G(V("current"), "/mask"), seed=G(V("current"), "/seed"))))
    construction_context = Merge(I("/context"), R(instruction=I("/instruction"), selectedBindings=V("active"), controls=G(V("current"), "/controls"),
        seed=G(V("current"), "/seed"), frozenSlots=Map(G(V("current"), "/bindings"), G(V("item"), "/slot")),
        previousNative=G(V("current"), "/previous"), counterexamples=G(V("current"), "/counterexamples"),
        variationScope=C(methodology["selectionPolicy"].get("variationScope", "owned-native-construction"))))

    if methodology.get("writtenPolicy", {}).get("schema") in ("asterion.written-method-rules/4", "asterion.written-method-rules/5", "asterion.written-method-rules/6"):
        from .knowledge_written_methodology import guarded_leaf_orders
        from .knowledge_providers import keyed
        if guarded_leaf_orders(methodology, keyed(methodology["taxonomy"]["entries"])):
            construction_context = Merge(construction_context, R(writtenCase=subset_context))

    if broad:
        construction_context = Merge(construction_context, R(
            replayDirection=G(V("current"), "/completeRow/preparation/direction", C(None))))

    def subset_row(native, receipt, *, construction=None):
        trace = {"preparation": G(construction if construction is not None else C({}), "/preparation",
            G(V("current"), "/proposedPreparation", C(None)))} if broad else {}
        return R(mask=G(V("current"), "/mask"), active=Map(V("active"), G(V("item"), "/identity")),
            activeSlots=Map(V("active"), G(V("item"), "/slot")), seed=G(V("current"), "/seed"), native=native,
            receipt=receipt, construction=construction if construction is not None else C(None),
            conceptMaterialization=G(V("current"), "/conceptMaterialization", C(None)), **trace,
            state=T(Q("eq", native, C(None)), C("unresolved-construction"), C("constructed")))

    def pending(row):
        return changed(phase=C("test-subset"), current=Merge(V("current"), R(pendingRow=row)))

    if methodology.get("roleFitting") is not None:
        proposal = L([("call", invoke("methodology.propose-native", R(state=V("nativeContext")))), ("native", G(V("call"), "/result/native", C(None)))],
            T(Q("eq", V("native"), C(None)), append_counterfactual(subset_row(C(None), G(V("call"), "/receipt"), construction=G(V("call"), "/result"))),
                changed(phase=C("fit-subset"), current=Merge(V("current"), R(
                    fitRequest=R(state=V("nativeContext"), native=V("native"), context=V("nativeContext")), fitting=C(None),
                    proposalReceipt=G(V("call"), "/receipt"), fitReceipts=C([]),
                    **({"proposedPreparation": G(V("call"), "/result/preparation")} if broad else {}))))))
        if "methodology.activate-concepts" in operation_ids:
            proposal = L([("concepts", invoke("methodology.activate-concepts", R(state=V("nativeContext"))))],
                T(G(V("concepts"), "/result/available"), L([
                    ("nativeContext", G(V("concepts"), "/result/state")),
                    ("current", Merge(V("current"), R(conceptMaterialization=V("concepts"))))], proposal),
                    append_counterfactual(subset_row(C(None), G(V("concepts"), "/receipt"), construction=G(V("concepts"), "/result")))))
    else:
        proposal = L([("call", invoke("methodology.construct", R(state=V("nativeContext")))), ("native", G(V("call"), "/result/native", C(None))),
            ("row", subset_row(V("native"), G(V("call"), "/receipt"), construction=G(V("call"), "/result")))],
            T(Q("eq", V("native"), C(None)), append_counterfactual(V("row")), pending(V("row"))))
    construct = L([("active", active), ("nativeContext", construction_context)], proposal)

    if methodology.get("roleFitting") is not None:
        fit_receipts = Concat(G(V("current"), "/fitReceipts"), List(G(V("call"), "/receipt")))
        fitted_native = T(Q("eq", G(V("result"), "/native"), C(None)), C(None), Merge(G(V("result"), "/native"),
            R(jointRoleConstruction=R(result=V("result"), proposalReceipt=G(V("current"), "/proposalReceipt"), fitReceipts=V("fitReceipts")))))
        if "methodology.activate-concepts" in operation_ids:
            fitted_native = T(Q("eq", G(V("result"), "/native"), C(None)), C(None), Merge(fitted_native,
                R(conceptConstruction=R(bindings=G(V("current"), "/fitRequest/state/selectedBindings"),
                    contributions=G(V("current"), "/conceptMaterialization/result/contributions"),
                    materializationReceipt=G(V("current"), "/conceptMaterialization/receipt"),
                    proposalReceipt=G(V("current"), "/proposalReceipt"), fitReceipts=V("fitReceipts"), taxonomyUnchanged=C(True)))))
        from .knowledge_written_methodology import owned_procedure_leaves
        from .knowledge_methodology_concepts import with_written_procedure_trace
        fitted_native = with_written_procedure_trace(fitted_native,
            G(V("current"), "/conceptMaterialization/result", C({})), owned_procedure_leaves(methodology))
        fit_step = L([("call", invoke("methodology.fit-roles-stage", G(V("current"), "/fitRequest"))),
            ("result", G(V("call"), "/result")), ("fitReceipts", fit_receipts), ("active", active)],
            T(G(V("result"), "/terminal"), L([("native", fitted_native),
                ("row", subset_row(V("native"), R(proposal=G(V("current"), "/proposalReceipt"), fits=V("fitReceipts")), construction=V("result")))],
                T(Q("eq", V("native"), C(None)), append_counterfactual(V("row")), pending(V("row")))),
                changed(phase=T(Q("eq", G(V("result"), "/resourceLimit"), C("role-search-work-slice")), C("fit-subset"), C("blocked")),
                    stopReason=T(Q("eq", G(V("result"), "/resourceLimit"), C("role-search-work-slice")), C(None), G(V("result"), "/resourceLimit")),
                    current=Merge(V("current"), R(fitting=G(V("result"), "/continuation"), fitReceipts=V("fitReceipts"))),
                    journal=journal(event("joint-role-search-retained", mask=G(V("current"), "/mask"), receipt=G(V("call"), "/receipt"),
                        evidence=G(V("result"), "/fit"))))))
    else:
        fit_step = Require(C(False), C(None), "Methodology-without-role-fitting-cannot-enter-a-role-stage")

    # A proper-subset design must actually satisfy its own constraints before
    # its exclusion by the full conjunction is a legitimate intervention witness.
    full_context = Merge(subset_context, R(bindings=G(V("current"), "/bindings")))
    test_subset = L([("active", active), ("row", G(V("current"), "/pendingRow")),
        ("subset", invoke("methodology.validate", R(native=G(V("row"), "/native"), context=subset_context))),
        ("full", T(Q("eq", Len(V("active")), Len(G(V("current"), "/bindings"))), V("subset"),
            invoke("methodology.validate", R(native=G(V("row"), "/native"), context=full_context)))),
        ("row", Merge(V("row"), R(subsetValidation=G(V("subset"), "/result"), fullConjunctionValidation=G(V("full"), "/result"),
            verificationReceipts=List(G(V("subset"), "/receipt"), G(V("full"), "/receipt")),
            state=T(Q("eq", G(V("subset"), "/result/valid"), C(True)), C("constructed"), C("invalid-subset-construction")))))],
        append_counterfactual(V("row")))

    full_row = At(G(V("current"), "/counterfactuals"), Z("sub", G(V("current"), "/subsetCount"), C(1)))
    finish_candidate = L([("full", full_row), ("native", G(V("full"), "/native")),
        ("integration", T(Q("eq", G(V("full"), "/state"), C("constructed")),
            invoke("methodology.integration", R(native=V("native"), counterfactuals=G(V("current"), "/counterfactuals"),
                requiredConcepts=Map(G(V("current"), "/bindings"), G(V("item"), "/identity")))),
            R(result=R(valid=C(False), state=C("native-construction-unavailable"), performed=C(False),
                counterfactuals=G(V("current"), "/counterfactuals")), receipt=C(None)))),
        ("candidate", R(index=G(V("current"), "/index"), native=V("native"), bindings=G(V("current"), "/bindings"),
            controls=G(V("current"), "/controls"), seed=G(V("current"), "/seed"),
            reproduction=G(V("current"), "/reproduction"),
            **({"preparation": G(V("full"), "/preparation")} if broad else {}),
            validation=G(V("full"), "/subsetValidation", R(valid=C(False), state=C("native-construction-unavailable"), performed=C(False))),
            integrationEvidence=G(V("integration"), "/result"), receipts=List(G(V("full"), "/receipt"), G(V("integration"), "/receipt")),
            interventionReceipts=Map(G(V("current"), "/counterfactuals"), R(mask=G(V("item"), "/mask"),
                construction=G(V("item"), "/receipt"), validation=G(V("item"), "/verificationReceipts", C([]))))))],
        changed(current=Merge(V("current"), R(pendingCandidate=V("candidate"), integrationReceipt=G(V("integration"), "/receipt"))),
            phase=T(Both(Q("eq", G(V("full"), "/state"), C("constructed")),
                Q("ne", G(V("candidate"), "/integrationEvidence/variableDiscovery/complete", C(False)), C(True))),
                C("discover-variables"), C("finalize-candidate"))))

    # Each page is an independently retained invocation over the exact same
    # native lattice. The native primitive validates the cursor's full digest.
    # No discovered field is silently dropped when the page bound is reached.
    discover_variables = L([
        ("candidate", G(V("current"), "/pendingCandidate")),
        ("previous", G(V("candidate"), "/integrationEvidence/variableDiscovery", C(None))),
        ("page", invoke("methodology.discover-variables", R(
            counterfactuals=G(V("current"), "/counterfactuals"),
            requiredConcepts=Map(G(V("current"), "/bindings"), G(V("item"), "/identity")),
            cursor=T(Q("eq", V("previous"), C(None)), C(None), R(
                after=G(V("previous"), "/nextAfter"), latticeDigest=G(V("previous"), "/latticeDigest")))))),
        ("result", G(V("page"), "/result")),
        ("checked", Require(Both(Q("eq", G(V("result"), "/schema"), C("asterion.native-intervention-discovery/1")),
            Q("eq", G(V("result"), "/independentAcceptance"), C(False)), Q("eq", G(V("result"), "/canonicalMutation"), C(False)),
            Either(Q("eq", V("previous"), C(None)), Q("eq", G(V("result"), "/latticeDigest"), G(V("previous"), "/latticeDigest", C(None)))),
            Either(Q("eq", G(V("result"), "/complete"), C(True)), Q("ne", G(V("result"), "/nextAfter"), G(V("previous"), "/nextAfter", C(None))))),
            V("result"), "same-native-variable-discovery-frontier")),
        ("frontier", Merge(V("checked"), R(
            variables=Concat(G(V("previous"), "/variables", C([])), G(V("checked"), "/variables")),
            unmeasuredCandidates=Concat(G(V("previous"), "/unmeasuredCandidates", C([])), G(V("checked"), "/unmeasuredCandidates")),
            examinedPaths=Z("add", G(V("previous"), "/examinedPaths", C(0)), G(V("checked"), "/examinedPaths")),
            pageReceipts=Concat(G(V("previous"), "/pageReceipts", C([])), List(G(V("page"), "/receipt")))))),
        ("candidate", Merge(V("candidate"), R(integrationEvidence=Merge(G(V("candidate"), "/integrationEvidence"), R(variableDiscovery=V("frontier"))))))],
        changed(current=Merge(V("current"), R(pendingCandidate=V("candidate"))),
            phase=T(G(V("frontier"), "/complete"), C("finalize-candidate"), C("discover-variables")),
            journal=journal(event("native-variable-discovery-page", index=G(V("candidate"), "/index"),
                latticeDigest=G(V("frontier"), "/latticeDigest"), receipt=G(V("page"), "/receipt"),
                nextAfter=G(V("frontier"), "/nextAfter"), complete=G(V("frontier"), "/complete")))))

    finalize_candidate = L([("candidate", G(V("current"), "/pendingCandidate")),
        ("population", T(Q("eq", G(V("current"), "/index"), Len(G(V("search"), "/population"))),
            Concat(G(V("search"), "/population"), List(V("candidate"))),
            Map(G(V("search"), "/population"), T(Q("eq", V("index"), G(V("current"), "/index")), V("candidate"), V("item"))))),
        ("cursor", Z("add", G(V("search"), "/candidateCursor"), C(1)))],
        changed(population=V("population"), current=C(None), candidateCursor=V("cursor"),
            archive=archive("observe", G(V("search"), "/archive"), V("candidate"), I("/context")),
            phase=T(Q("eq", V("cursor"), Len(G(V("search"), "/targetIndices"))), C("prepare-population-selection"), C("begin-candidate")),
            journal=journal(event("candidate-constructed-and-examined", index=G(V("candidate"), "/index"),
                nativeDigest={"op": "digest", "domain": "Methodology-native-candidate/v1", "value": V("candidate")},
                integrationReceipt=G(V("current"), "/integrationReceipt")))))

    # A pair collision repairs the later candidate first. An unmet whole-set
    # coverage obligation can require every candidate; the old native population
    # remains a real counterexample, and frozen concept bindings are retained.
    repair_targets = {"op": "sort", "order": "numeric", "value": {"op": "unique", "value": Fold(G(V("validation"), "/failures"), C([]),
        Concat(V("targets"), T(Q("ne", G(V("failure"), "/candidate", C(None)), C(None)), List(G(V("failure"), "/candidate")),
            T(Q("ne", G(V("failure"), "/pair", C(None)), C(None)), List(At(G(V("failure"), "/pair"), C(1))), Range(C(0), I("/count"))))),
        "failure", "targets")}}
    prepare_selection = changed(phase=C("select-population"),
        selectionSearch=archive("select-initial", G(V("search"), "/archive"), G(V("search"), "/population"), I("/context"),
            G(V("search"), "/selectionSearch/best", C(None))))
    selection_step = L([("selectionSearch", archive("select-step", G(V("search"), "/selectionSearch")))],
        changed(selectionSearch=V("selectionSearch"),
            phase=T(Either(G(V("selectionSearch"), "/complete"), Q("ne", G(V("selectionSearch"), "/blocked"), C(None))),
                C("compare-population"), C("select-population")),
            population=T(Q("eq", G(V("selectionSearch"), "/best"), C(None)), G(V("search"), "/population"),
                G(V("selectionSearch"), "/best/population"))))
    needs_exploration = Q("lt", Z("add", G(V("search"), "/repair"), C(1)), C(methodology["archiveSearch"]["bounds"]["minimumGenerations"]))
    population = L([("call", invoke("methodology.population", R(candidates=G(V("search"), "/population"), requested=I("/count")))),
        ("validation", G(V("call"), "/result")), ("targets", T(needs_exploration, Range(C(0), I("/count")), repair_targets)),
        ("nextJournal", journal(event("whole-population-compared", receipt=G(V("call"), "/receipt"), evidence=V("validation"))))],
        T(Both(Q("eq", G(V("validation"), "/state"), C("native-predicates-satisfied")), {"op": "not", "value": needs_exploration}),
            changed(phase=C("realize"), validation=V("validation"), outputIndex=C(0), outputs=C([]), journal=V("nextJournal")),
            T(Both(Q("lt", G(V("search"), "/repair"), I("/maximumRepairs")), Q("gt", Len(V("targets")), C(0))),
                changed(phase=C("begin-candidate"), validation=V("validation"), repair=Z("add", G(V("search"), "/repair"), C(1)),
                    targetIndices=V("targets"), candidateCursor=C(0), current=C(None), journal=V("nextJournal")),
                stopped("native-population-repair-bound", terminal=True, validation=V("validation"), journal=V("nextJournal")))))

    producer = I("/producer")
    production_inputs = Merge(G(producer, "/inputs"), Obj(List(List(G(producer, "/constructionRole"),
        R(native=G(V("candidate"), "/native"), constraints=G(V("candidate"), "/validation"), integration=G(V("candidate"), "/integrationEvidence"),
            source=R(authority=C(methodology["authority"]), operation=C(operation_ids["methodology.construct"])),
            retainedBindings=G(V("candidate"), "/bindings"))))),
        R(seed=G(V("candidate"), "/seed"), revision=G(producer, "/revision"), instruction=I("/instruction")))
    realize = L([("candidate", At(G(V("search"), "/population"), G(V("search"), "/outputIndex"))),
        ("production", {"op": "native.invoke", "request": Merge(native_request_scope(producer), R(inputs=production_inputs,
            seed={"op": "digest", "domain": "Methodology-native-realization-seed/v1", "bytes": True, "value": G(V("candidate"), "/seed")}))}),
        ("next", Z("add", G(V("search"), "/outputIndex"), C(1)))],
        changed(phase=T(Q("eq", V("next"), I("/count")), C("finished"), C("realize")), terminal=Q("eq", V("next"), I("/count")),
            outputs=Concat(G(V("search"), "/outputs"), List(R(index=G(V("candidate"), "/index"), production=V("production")))), outputIndex=V("next"),
            journal=journal(event("native-design-realized", index=G(V("candidate"), "/index"), receipt=G(V("production"), "/receipt"),
                source=R(namespace=G(V("production"), "/namespace"), revision=G(V("production"), "/revision"), mechanism=G(V("production"), "/mechanism"))))))

    dispatch = Require(C(False), C(None), "recognized-authenticated-Methodology-experiment-phase")
    stages = {"select": selection, "begin-candidate": begin, "construct-subset": construct, "fit-subset": fit_step,
        "test-subset": test_subset, "finish-candidate": finish_candidate, "discover-variables": discover_variables,
        "finalize-candidate": finalize_candidate, "prepare-population-selection": prepare_selection,
        "select-population": selection_step, "compare-population": population, "realize": realize,
        "finished": V("search"), "blocked": V("search")}
    for phase, body in reversed(list(stages.items())):
        dispatch = T(Q("eq", G(V("search"), "/phase"), C(phase)), body, dispatch)
    continuation = R(protocol=C("asterion.methodology-laboratory/1"), context=context_digest, search=V("next"))
    ordinary = Require(Both(Q("gt", I("/count"), C(0)), Q("ge", I("/maximumRepairs"), C(0)), Q("gt", I("/maximumStageSteps"), C(0))),
        L([("methodology", owned_profile_domain(profile_id, "methodology")),
            ("retained", T(Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0)), C(None), G(V("taskContext"), "/continuation"))),
            ("search", T(Q("eq", V("retained"), C(None)), initial,
                Require(Both(Q("eq", G(V("retained"), "/protocol"), C("asterion.methodology-laboratory/1")),
                    Q("eq", G(V("retained"), "/context"), context_digest)), G(V("retained"), "/search"), "pinned-Methodology-experiment-context"))),
            ("current", G(V("search"), "/current")), ("next", Require(current_source, dispatch, "current-owned-Methodology-construction-closure"))],
            R(protocol=C("asterion.continuation/1"), status=T(G(V("next"), "/terminal"), C("completed"),
                T(Q("eq", G(V("next"), "/phase"), C("blocked")), C("paused"), C("yielded"))), phase=G(V("next"), "/phase"),
                nativeState=R(state=T(Q("ne", G(V("next"), "/stopReason"), C(None)), G(V("next"), "/stopReason"),
                    T(G(V("next"), "/terminal"), C("constructed-native-population"), C("experiment-in-progress"))),
                    population=G(V("next"), "/population"), validation=G(V("next"), "/validation"), outputs=G(V("next"), "/outputs"),
                    archive=G(V("next"), "/archive"), selectionSearch=G(V("next"), "/selectionSearch"),
                    current=G(V("next"), "/current"), selections=G(V("next"), "/selection"), journal=G(V("next"), "/journal"),
                    phase=G(V("next"), "/phase"), repair=G(V("next"), "/repair"), receiverModified=C(False), canonicalMutation=C(False),
                    empiricalAcceptance=C("pending-independent-finished-work-evaluation")),
                continuation=T(G(V("next"), "/terminal"), C(None), continuation),
                retainedArtifacts=Map(G(V("taskContext"), "/artifacts/artifacts"), G(V("item"), "/artifact")))),
        "Methodology-experiment-request-work-grant")
    program = task_inputs(Program(ordinary, functions))
    family_bound = C(True)
    if broad:
        # Bind the *outer* scheduler context after rebinding request inputs.
        # Neither an ordinary context nor a resumed frontier can supply or
        # erase sibling comparisons, including in archive subset selection.
        key = "methodology.related-history"
        if key in program["functions"]:
            from .knowledge_providers import fail
            fail("native_function_collision", "Cannot shadow the authenticated population history")
        program["functions"][key] = {"parameters": [], "body": G(I("/context"), "/populationFamily/points", C([]))}
        family_bound = Both(Q("eq", G(V("taskContext"), "/context"), I("/context")),
            Either(Q("eq", G(I("/context"), "/variationOf", C(None)), C(None)),
                   Q("eq", G(I("/context"), "/populationFamily/schema", C(None)), C("asterion.character-broad-history/1"))))
    program["body"] = L([("taskContext", {"op": "native.query", "request": C({"operation": "taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")),
            Q("eq", G(V("taskContext"), "/authenticated"), C(True)), Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation)),
            Q("eq", G(V("taskContext"), "/request"), I("/request")), family_bound), program["body"], "live-host-authenticated-Methodology-Laboratory"))
    return program
