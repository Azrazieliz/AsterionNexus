"""Advance bounded native E04 mechanics and raster work through authenticated stages."""
from __future__ import annotations

from ..knowledge_providers import (At, Both, C, Call, Concat, Either, Filter, G, I, L, Len, List, Map, Merge, Program, Q, R,
    Require, T, V, Z)
from ..knowledge_motion import _constructed_fraction
from .contracts import OwnedFault
from .production_native import native_invocation, native_result
from .visual_tiling_native import _request


def spatial_render_policy(value, extent):
    """Admit an owned explicit scheduling/output budget, not a new quality rule."""
    names = ("maximumFrames", "maximumEncodedFrameBytes")
    if (not isinstance(value, dict) or not set(names) <= set(value) <= set(names) | {"maximumConventionalSceneKeys"}
            or any(type(value[k]) is not int or value[k] <= 0 for k in value)):
        raise OwnedFault("invalid_resource_profile", "Long spatial rendering needs explicit frame and encoded-picture limits")
    if not extent[0] <= value["maximumFrames"] <= (2**32-1):
        raise OwnedFault("invalid_resource_profile", "The spatial render grant cannot omit the existing native frame count")
    return dict(value)


def spatial_continuation(namespace, plan, entries, functions, setup, correction_steps):
    from .animation_exports import admitted_ugoira_task_clock
    context, state = V("taskContext"), V("state")
    captured = I("/request")
    prior = G(context,"/continuation",C(None))
    first = Q("eq",prior,C(None))
    defaults = plan["request_defaults"]
    request = Merge(C(defaults),captured)
    # Existing shared motion/geometry functions read fields such as the
    # producer revision from the invocation root. Within an authenticated
    # continuation they must read the captured request, including internal
    # functions called by the solver, not the outer stage envelope.
    for name, signature in tuple(functions.items()):
        functions[name] = {**signature, "body": _request(signature["body"],request)}
    _,height,width = plan["extent"]
    policy = plan["spatial_long_render"]
    operation = plan["operation"]
    scope = {"op":"digest","domain":"owned-spatial-render-task/v1","value":R(entry=G(context,"/entry"),request=request,
        context=G(context,"/context"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),
        numericPolicy=G(context,"/numericPolicy"),policy=C(policy))}
    invoke = lambda name, inputs: G(native_invocation(namespace,entries[name],inputs),"/result")
    define = lambda name,args,body: functions.update({"spatialTask."+name:{"parameters":args,"body":body}})
    call = lambda name,*args: Call("spatialTask."+name,*args)
    rat = lambda value, numerator, denominator: {"op":"rational","value":value,
        "scale":_constructed_fraction(numerator,denominator)}
    mov=Q("eq",G(V("captured"),"/outputFormat"),C("mov"))
    ugoira=Q("eq",G(V("captured"),"/outputFormat"),C("ugoira"))
    single_pass=Q("ne",G(V("captured"),"/outputFormat"),C("apng"))
    clock_max=T(mov,C(2**32-1),C(65535))
    define("frame-grant",["captured"],Require(Both(Q("gt",G(V("captured"),"/frameCount"),C(0)),
        Q("le",G(V("captured"),"/frameCount"),C(policy["maximumFrames"])),
        Q("in",G(V("captured"),"/outputFormat"),C(["apng","ugoira","mov"])),
        T(ugoira,Q("le",G(V("captured"),"/frameCount"),C(65533)),C(True)),
        T(single_pass,Q("ne",G(V("captured"),"/playback",C("auto")),C("repeat")),C(True))),G(V("captured"),"/frameCount"),
        "actual-long-spatial-frame-grant-and-selected-format-repeat-capability"))
    define("render-state",["captured","prepared"],L([
        ("count",call("frame-grant",V("captured"))),
        ("solved",Require(G(V("prepared"),"/converged"),G(V("prepared"),"/solved"),
            "spatial-window-render-needs-converged-actual-solver-state")),
        ("motion",G(V("prepared"),"/motion")),
        ("delay",rat(G(V("motion"),"/duration"),C(1),V("count"))),
        ("exactClock",Require(Both(Q("gt",G(V("delay"),"/numerator"),C(0)),
            T(ugoira,admitted_ugoira_task_clock(V("delay"),G(V("motion"),"/duration"),plan.get("ugoira_clock","exact")),Both(Q("le",G(V("delay"),"/numerator"),clock_max),
                Q("le",G(V("delay"),"/denominator"),clock_max)))),
            V("delay"),"actual-long-spatial-exact-frame-clock")),
        ("animated",Call("motion.timeline",G(V("prepared"),"/scene"),V("motion"),V("solved"),G(V("captured"),"/motionSources",C([])),
            G(V("prepared"),"/materialChannels",C(None)))),
        ("style",Call("spatial.style.admit-uniform",G(V("captured"),"/nativeSpatialStyle",C(None)),
            G(V("motion"),"/duration"),V("count"))),
        ("eventRequirements",G(V("prepared"),"/eventRequirements",C(None))),
        ("eventAdmission",Require(T(Q("eq",V("eventRequirements"),C(None)),C(True),
            Both(Q("gt",Len(V("eventRequirements")),C(0)),
                Q("eq",Len({"op":"unique","value":Map(V("eventRequirements"),G(V("item"),"/id"))}),
                    Len(V("eventRequirements"))))),C(True),"actual-nonempty-unique-authored-spatial-event-set")),
    ],R(schema=C("asterion.spatial-render-state/2"),scene=G(V("prepared"),"/scene"),animated=V("animated"),motion=V("motion"),
        solved=V("solved"),observations=G(V("prepared"),"/observations"),view=G(V("prepared"),"/view"),
        verifiedEdit=G(V("prepared"),"/verifiedEdit"),correctionSearch=G(V("prepared"),"/correctionSearch",C([])),frameCount=V("count"),
        themeBinding=G(V("prepared"),"/themeBinding",C(None)),
        style=V("style"),spatialEvents=C(None),eventRequirements=V("eventRequirements"),eventProofs=C([]),
        eventsReady=Q("eq",V("eventRequirements"),C(None)),failed=C(None),
        retryProposal=G(V("prepared"),"/retryProposal",C(None)),delay=V("exactClock"),frames=C([]))))
    exact_event_requirements=G(state,"/eventRequirements",C(None))
    exact_event_proofs=G(state,"/eventProofs",C([]))
    candidate_events=V("closedEvents")
    define("reject-provisional-event-candidate",["proposalState","eventFailure","sequenceIndex"],L([
        ("history",G(V("proposalState"),"/search/trace")),
        ("last",Z("sub",Len(V("history")),C(1))),
        ("current",G(V("proposalState"),"/search/current")),
        ("record",Map(V("history"),T(Q("eq",G(V("item"),"/iteration"),V("last")),
            Merge(V("item"),R(converged=C(False),mechanicalConverged=C(True),eventRejected=C(True),
                independentEventSequence=V("sequenceIndex"))),V("item")))),
        ("rejected",Merge(V("current"),R(converged=C(False),mechanicalConverged=C(True),eventAssessment=V("eventFailure")))),
    ],Merge(V("proposalState"),R(candidate=C(None),search=R(current=V("rejected"),trace=V("record")),
        failed=T(Q("ge",Len(V("history")),C(correction_steps)),R(state=C("unclosed-generated-spatial-event-frontier"),
            assessment=V("rejected"),trace=V("record"),published=C(False)),C(None))))))
    # Each outer task step observes one authored sequence over the exact
    # already solved world trajectory. Do not retry all previously accepted
    # sequences in the frame-assembly stage or publish an unresolved frame.
    define("advance-event-verification",["state"],L([
        ("index",Len(exact_event_proofs)),
        ("required",At(Require(Q("lt",V("index"),Len(exact_event_requirements)),
            exact_event_requirements,"actual-next-spatial-event-sequence-is-within-enrollment"),V("index"))),
        ("observed",Call("spatial.events.observe",List(V("required")),G(state,"/animated"),G(state,"/solved"),G(state,"/view",C(None)),C([width,height]))),
        ("one",Require(Both(Q("eq",Len(G(V("observed"),"/requirements")),C(1)),
            Q("eq",Len(G(V("observed"),"/observation/sequences")),C(1))),
            At(G(V("observed"),"/observation/sequences"),C(0)),"actual-spatial-event-return-must-observe-one-authored-sequence")),
        ("valid",Both(Call("spatial.events.complete",V("observed")),Q("eq",G(V("one"),"/id"),G(V("required"),"/id")))),
        ("closedEvents",Concat(exact_event_proofs,List(R(index=V("index"),expected=G(V("required"),"/id"),
            observation=V("one"),bindingDigest=G(V("observed"),"/bindingDigest"))))),
        ("complete",Q("eq",Len(candidate_events),Len(exact_event_requirements))),
        ("receipt",T(V("complete"),R(schema=C("asterion.spatial-event-observation/1"),requirements=exact_event_requirements,
            observation=R(complete=C(True),sequences=Map(candidate_events,G(V("item"),"/observation")),
                scope=C("individually-journaled-native-world-anchor-sequences"),contactLoadOrGraspProved=C(False),
                rasterVisibilityProved=C(False),empiricalAcceptance=C("pending")),
            bindingDigest={"op":"digest","domain":"owned-E04-spatial-typed-events-staged/v1","value":R(
                coordinateProof=G(state,"/animated/timeline/coordinateProofBinding"),requirements=exact_event_requirements,
                orderedIndependentBindings=Map(candidate_events,G(V("item"),"/bindingDigest")))}),C(None)))],
        T(V("valid"),Merge(state,R(eventProofs=candidate_events,eventsReady=V("complete"),spatialEvents=V("receipt"),
            retryProposal=T(V("complete"),C(None),G(state,"/retryProposal",C(None))))),
            T(Q("ne",G(state,"/retryProposal",C(None)),C(None)),
                call("reject-provisional-event-candidate",G(state,"/retryProposal"),V("observed"),V("index")),
                Merge(state,R(failed=R(state=C("spatial-event-obligations-unresolved"),sequenceIndex=V("index"),
                    spatialEvents=V("observed"),published=C(False))))))))
    define("native-setup",["captured"],_request(setup,V("captured")))
    base=V("setup")
    setup_fields=R(scene=G(base,"/scene"),observations=G(base,"/observations"),prior=G(base,"/prior"),edit=G(base,"/edit"),
        themeBinding=G(base,"/themeBinding",C(None)),
        eventRequirements=G(base,"/eventRequirements",C(None)),materialChannels=G(base,"/materialChannels",C(None)))
    solve_schema=C("asterion.spatial-solve-state/3")
    cycle_schema=C("asterion.spatial-cycle-state/1")
    render_schema=C("asterion.spatial-render-state/2")
    proposal_schema=C("asterion.spatial-generated-proposal-state/2")
    define("initialize",["captured"],L([
        ("count",call("frame-grant",V("captured"))),
        ("authored",G(V("captured"),"/nativeDynamics",C(None))),
        ("setup",call("native-setup",V("captured")))],
        T(Q("eq",V("authored"),C(None)),
            R(schema=proposal_schema,setup=base,search=C(None),candidate=C(None),failed=C(None)),
            L([("setup",Merge(base,R(eventRequirements=Call("motion.schedule-events",G(base,"/motion"),G(base,"/eventRequirements",C(None)))))),
               ("admitted",Call("motion.validate",G(base,"/scene"),
                Call("spatial.action.bind-plan",G(base,"/motion"),G(base,"/eventRequirements",C(None))))),
               ("ready",T(Either(G(V("admitted"),"/periodic"),Both(
                    Q("ne",G(V("admitted"),"/liquidChannel",C(None)),C(None)),Q("gt",Len(G(base,"/observations")),C(0)))),
                    Call("motion.prepare-solve",G(base,"/scene"),V("admitted"),G(base,"/observations")),
                    Call("motion.prepare-receiver",G(base,"/scene"),V("admitted"),G(base,"/observations"))))],
              T(Q("ne",G(V("admitted"),"/liquidChannel",C(None)),C(None)),
                L([("liquidSource",Call("motion.liquid-source",G(V("ready"),"/motion"),G(base,"/observations"),V("ready")))],
                    R(schema=solve_schema,setup=setup_fields,planned=Merge(V("ready"),R(
                            definitions=Map(G(V("ready"),"/definitions",C([])),Merge(V("item"),R(collisionGeometry=C(None)))))),
                        frames=C([]),definitions=C([]),
                        clock=C({"numerator":0,"denominator":1}),current=G(V("ready"),"/initial"),liquidSource=V("liquidSource"),
                        liquidPeriodic=G(V("admitted"),"/periodic"),liquidFrontier=C(None),liquidConservation=C(None),failed=C(None))),
                T(G(V("admitted"),"/periodic"),
                Require(G(V("ready"),"/controlReady"),
                    R(schema=cycle_schema,setup=setup_fields,planned=V("ready"),frontier=C(None),solved=C(None),failed=C(None)),
                    "periodic-spatial-path-requires-all-selected-Motion-controls"),
                R(schema=solve_schema,setup=setup_fields,planned=V("ready"),frames=C([]),
                  definitions=C([]),clock=C({"numerator":0,"denominator":1}),current=G(V("ready"),"/initial"),failed=C(None))))))))
    nested=G(state,"/candidate")
    work=G(nested,"/work")
    search=G(state,"/search")
    chosen=V("choice")
    current=V("assessment")
    define("retain-generated-assessment",["state","choice","assessment"],L([
        ("priorTrace",G(search,"/trace",C([]))),
        ("decision",R(iteration=Len(V("priorTrace")),seed=G(chosen,"/seed"),
            previousAssessmentDigest=T(Q("eq",search,C(None)),C(None),
                {"op":"digest","domain":"owned-E04-correction-frontier/v1","value":G(search,"/current")}),
            converged=G(current,"/converged"),admission=G(current,"/admission/accepted"),
            assessmentDigest={"op":"digest","domain":"owned-E04-checked-spatial-candidate/v1","value":current})),
        ("history",T(Q("eq",search,C(None)),V("priorTrace"),Concat(V("priorTrace"),List(V("decision"))))),
        ("exhausted",Both(Q("eq",G(current,"/converged"),C(False)),Q("ge",Len(V("history")),C(correction_steps))))],
        Merge(state,R(candidate=C(None),search=R(current=current,trace=V("history")),
            failed=T(V("exhausted"),R(state=C("unclosed-generated-spatial-correction-frontier"),
                assessment=current,trace=V("history")),C(None))))))
    define("begin-generated-candidate",["state"],L([
        ("setup",G(state,"/setup")),
        ("choice",T(Q("eq",search,C(None)),R(motion=G(base,"/motion"),seed=C(None)),
            Call("motion.correction-proposal",G(base,"/scene"),G(base,"/baseEncoded"),G(base,"/observations"),
                search,Len(G(search,"/trace")),G(base,"/eventRequirements",C(None)),G(base,"/prior",C(None))))),
        ("setup",Merge(base,R(eventRequirements=Call("motion.schedule-events",G(chosen,"/motion"),G(base,"/eventRequirements",C(None)))))),
        ("admission",{"op":"attempt","value":Call("motion.validate",G(base,"/scene"),
            Call("spatial.action.bind-plan",G(chosen,"/motion"),G(base,"/eventRequirements",C(None))))}),
    ],T(G(V("admission"),"/accepted"),L([
        ("motion",Require(Q("eq",G(G(V("admission"),"/value"),"/liquidChannel",C(None)),C(None)),
            G(V("admission"),"/value"),"generated-liquid-discretization-requires-explicit-owned-surface-channel")),
        ("periodic",G(V("motion"),"/periodic")),
        ("ready",T(V("periodic"),Call("motion.prepare-solve",G(base,"/scene"),V("motion"),G(base,"/observations")),
            Call("motion.prepare-receiver",G(base,"/scene"),V("motion"),G(base,"/observations"))))],
        T(T(V("periodic"),G(V("ready"),"/controlReady"),C(True)),
            Merge(state,R(candidate=R(choice=chosen,admission=V("admission"),work=T(V("periodic"),
                R(schema=cycle_schema,setup=setup_fields,planned=V("ready"),frontier=C(None),solved=C(None),failed=C(None)),
                R(schema=solve_schema,setup=setup_fields,planned=V("ready"),frames=C([]),definitions=C([]),
                    clock=C({"numerator":0,"denominator":1}),current=G(V("ready"),"/initial"),failed=C(None)))))),
            call("retain-generated-assessment",state,chosen,R(motion=V("motion"),converged=C(False),admission=V("admission"),
                solved=R(initial=G(V("ready"),"/initial"),frames=C([]),definitions=G(V("ready"),"/definitions"),
                    converged=C(False),state=C("native-Motion-applicability-unresolved")))))),
        call("retain-generated-assessment",state,chosen,R(motion=G(chosen,"/motion"),admission=V("admission"),solved=C(None),converged=C(False))))))
    define("advance-cycle",["state"],L([
        ("plan",G(state,"/planned")),("motion",G(V("plan"),"/motion")),
        ("trial",invoke("mechanical_cycle_stage",R(initial=G(V("plan"),"/initial"),stateScale=G(V("motion"),"/stateScale"),
            fixed=G(V("motion"),"/fixed"),steps=G(V("plan"),"/definitions"),frontier=G(state,"/frontier")))),
        ("completed",Q("eq",G(V("trial"),"/state"),C("completed"))),
        ("solution",T(V("completed"),Call("contact.projector.verify-cycle",V("motion"),G(V("trial"),"/solution")),C(None))),
    ],T(V("completed"),Merge(state,R(frontier=C(None),solved=V("solution"),
        failed=T(G(V("solution"),"/converged"),C(None),R(state=C("unclosed-periodic-spatial-shooting"),result=V("solution"))))),
        Merge(state,R(frontier=G(V("trial"),"/frontier"))))))
    define("advance-periodic-liquid",["state"],L([
        ("native",invoke("mechanical_fluid_stage",R(source=G(state,"/liquidSource"),frontier=G(state,"/liquidFrontier")))),
        ("done",G(V("native"),"/complete")),
        ("checked",Require(Both(Q("eq",G(V("native"),"/frame"),C(None)),
            T(V("done"),Both(Q("eq",G(V("native"),"/frontier"),C(None)),
                G(V("native"),"/solution/converged"),G(V("native"),"/solution/conservation/closureRequired"),
                Q("eq",Len(G(V("native"),"/solution/frames")),Len(G(state,"/planned/motion/steps")))),
                Both(Q("eq",G(V("native"),"/solution"),C(None)),
                    Q("eq",G(V("native"),"/frontier/schema"),C("asterion.native-periodic-liquid-pass-frontier/1")),
                    Q("eq",G(V("native"),"/frontier/terminalClock"),G(state,"/planned/motion/duration")),
                    Q("eq",G(V("native"),"/frontier/completedWarmPasses"),
                        Z("add",G(state,"/liquidFrontier/completedWarmPasses",C(0)),C(1)))))),
            V("native"),"only complete authenticated liquid warm passes can resume this periodic source")),
        ("solution",G(V("checked"),"/solution")),
    ],T(V("done"),Merge(state,R(planned=Merge(G(state,"/planned"),R(initial=G(V("solution"),"/initial"))),
        frames=G(V("solution"),"/frames"),definitions=Map(G(state,"/planned/definitions"),Merge(V("item"),R(collisionGeometry=C(None)))),
        clock=G(state,"/planned/motion/duration"),current=G(V("solution"),"/state"),
        liquidConservation=G(V("solution"),"/conservation"),liquidFrontier=C(None))),
        Merge(state,R(liquidFrontier=G(V("checked"),"/frontier"))))))
    define("advance-liquid",["state"],L([
        ("index",Len(G(state,"/frames"))),
        ("step",At(G(state,"/planned/motion/steps"),V("index"))),
        ("cached",G(state,"/planned/definitions",C([]))),
        ("definition",T(Q("eq",Len(V("cached")),C(0)),Call("motion.step-definition",
            G(state,"/planned/motion"),V("step"),G(state,"/clock"),G(state,"/setup/observations"),G(state,"/planned/receiverState")),
            At(V("cached"),V("index")))),
        ("native",invoke("mechanical_fluid_stage",R(source=G(state,"/liquidSource"),frontier=G(state,"/liquidFrontier")))),
        ("frame",Require(Both(G(V("native"),"/frame/converged"),
            Q("eq",G(V("native"),"/frame/integration/sourceClock/start"),G(state,"/clock")),
            Q("eq",G(V("native"),"/frame/integration/sourceClock/end"),G(V("step"),"/time"))),
            G(V("native"),"/frame"),"actual-retained-liquid-source-window-and-complete-swept-verification")),
        ("complete",Q("eq",Len(G(state,"/planned/motion/steps")),
            Z("add",V("index"),C(1)))),
        ("joined",Require(Both(Q("eq",V("complete"),G(V("native"),"/complete")),
            T(V("complete"),Both(Q("ne",G(V("native"),"/conservation"),C(None)),Q("eq",G(V("native"),"/frontier"),C(None))),
                Both(Q("eq",G(V("native"),"/frontier/schema"),C("asterion.native-liquid-window-frontier/2")),
                    Q("eq",G(V("native"),"/frontier/clock"),G(V("step"),"/time")),
                    Q("eq",G(V("native"),"/frontier/state"),G(V("frame"),"/state"))))),
            V("native"),"exact-native-liquid-flux-stage-completion-or-original-clock-frontier")),
    ],Merge(state,R(frames=Concat(G(state,"/frames"),List(V("frame"))),
        definitions=Concat(G(state,"/definitions"),List(Merge(V("definition"),R(collisionGeometry=C(None))))),
        clock=G(V("step"),"/time"),current=G(V("frame"),"/state"),liquidFrontier=G(V("joined"),"/frontier"),
        liquidConservation=G(V("joined"),"/conservation")))))
    coupled_staging="mechanical_step_stage" in entries
    current_inputs=Merge(V("definition"),R(state=G(state,"/current")))
    ordinary=invoke("mechanical_step",current_inputs)
    actual_step=invoke("mechanical_step_stage",Merge(current_inputs,R(frontier=G(state,"/forceFrontier",C(None))))) if coupled_staging else ordinary
    completed=Q("eq",G(V("nativeStep"),"/state"),C("completed")) if coupled_staging else C(True)
    computed=G(V("nativeStep"),"/solution") if coupled_staging else V("nativeStep")
    finalize_fields=dict(frames=Concat(G(state,"/frames"),List(V("computed"))),
        definitions=Concat(G(state,"/definitions"),List(Merge(V("definition"),R(collisionGeometry=C(None))))),clock=G(V("step"),"/time"),
        current=G(V("computed"),"/state"),failed=T(G(V("computed"),"/converged"),C(None),R(index=V("index"),result=V("computed"))))
    if coupled_staging:finalize_fields["forceFrontier"]=C(None)
    define("advance-mechanics",["state"],L([
        ("index",Len(G(state,"/frames"))),
        ("motion",G(state,"/planned/motion")),
        ("step",At(G(V("motion"),"/steps"),V("index"))),
        ("definition",Call("motion.step-definition",V("motion"),V("step"),G(state,"/clock"),
            G(state,"/setup/observations"),G(state,"/planned/receiverState"))),
        ("receiptsReady",Call("motion.controls-ready",V("definition"))),
        ("nativeStep",T(V("receiptsReady"),actual_step,C(None)))],
        T(V("receiptsReady"),T(completed,L([("computed",computed)],Merge(state,R(**finalize_fields))),
            Merge(state,R(forceFrontier=Require(Both(Q("eq",G(V("nativeStep"),"/state"),C("yielded")),
                Either(Q("eq",G(V("nativeStep"),"/frontier/schema"),C("asterion.native-force-solve-frontier/1")),
                    Q("eq",G(V("nativeStep"),"/frontier/schema"),C("asterion.native-finite-contact-subdivision-frontier/1")),
                    Q("eq",G(V("nativeStep"),"/frontier/schema"),C("asterion.native-affine-impact-frontier/1")))),
                G(V("nativeStep"),"/frontier"),"authenticated-intermediate-actual-coupled-force-step")))),
            Merge(state,R(failed=R(index=V("index"),state=C("selected-native-Motion-field-unresolved"),
                controlReceipts=G(V("definition"),"/controlReceipts")))))))
    define("advance-solve",["state"],T(Q("ne",G(state,"/liquidSource",C(None)),C(None)),
        T(G(state,"/liquidPeriodic",C(False)),call("advance-periodic-liquid",state),call("advance-liquid",state)),call("advance-mechanics",state)))
    define("prepared-spatial",["state","captured","solved"],L([
        ("setup",G(state,"/setup")),("motion",G(state,"/planned/motion")),
        ("baseView",T(Q("ne",G(V("captured"),"/view",C(None)),C(None)),G(V("captured"),"/view"),T(Q("ne",G(V("setup"),"/prior"),C(None)),G(V("setup"),"/prior/view"),G(V("motion"),"/view")))),
        ("view",Call("spatial.calibrated-light-view",V("baseView"),G(V("setup"),"/scene/frame"),
            G(V("motion"),"/duration"),G(V("captured"),"/nativeInputs/meteredLighting",C([])))),
        ("edit",T(Q("eq",G(V("setup"),"/prior"),C(None)),C(None),
            Call("spatial.edit.verify",G(V("setup"),"/edit"),G(V("setup"),"/prior"),V("solved"),V("motion"),G(V("setup"),"/observations"),V("view")))),
    ],R(scene=G(V("setup"),"/scene"),observations=G(V("setup"),"/observations"),motion=V("motion"),solved=V("solved"),
        view=V("view"),verifiedEdit=V("edit"),eventRequirements=G(V("setup"),"/eventRequirements",C(None)),
        themeBinding=G(V("setup"),"/themeBinding",C(None)),
        materialChannels=G(V("setup"),"/materialChannels",C(None)),converged=C(True))))
    def shared_solution(initial,frames,definitions,solution):
        return R(initial=initial,frames=Call("motion.flatten-solver-frames",frames),definitions=definitions,solution=solution,
            collisionGeometry=G(state,"/planned/collisionGeometry"),receiverState=G(state,"/planned/receiverState"),timeUnit=C("s"),
            converged=C(True))
    define("prepared-after-solve",["state","captured"],call("prepared-spatial",state,V("captured"),
        shared_solution(G(state,"/planned/initial"),G(state,"/frames"),
            Map(G(state,"/definitions"),Merge(V("item"),R(collisionGeometry=G(state,"/planned/collisionGeometry")))),
            R(state=G(state,"/current"),converged=C(True),
                scope=T(Q("eq",G(state,"/liquidConservation",C(None)),C(None)),
                    C("individually-journaled-native-nonperiodic-steps"),C("bounded-conserved-liquid-surface")),
                conservation=G(state,"/liquidConservation",C(None))))))
    define("prepared-after-cycle",["state","captured"],call("prepared-spatial",state,V("captured"),
        shared_solution(G(state,"/solved/initial"),G(state,"/solved/frames"),G(state,"/planned/definitions"),G(state,"/solved"))))
    nested_periodic=Q("eq",G(work,"/schema"),cycle_schema)
    nested_failure=Q("ne",G(work,"/failed",C(None)),C(None))
    nested_finished=T(nested_periodic,Q("ne",G(work,"/solved"),C(None)),
        Q("eq",Len(G(work,"/frames")),Len(G(work,"/planned/motion/steps"))))
    define("finish-generated-candidate",["state"],L([
        ("periodic",nested_periodic),
        ("converged",Q("eq",nested_failure,C(False))),
        ("actual",T(V("periodic"),G(work,"/solved"),R(state=G(work,"/current"),
            converged=V("converged"),scope=C("individually-journaled-generated-native-steps")))),
        ("initial",T(V("periodic"),G(V("actual"),"/initial"),G(work,"/planned/initial"))),
        ("frames",T(V("periodic"),G(V("actual"),"/frames"),G(work,"/frames"))),
        ("definitions",T(V("periodic"),G(work,"/planned/definitions"),
            Map(G(work,"/definitions"),Merge(V("item"),R(collisionGeometry=G(work,"/planned/collisionGeometry")))))),
        ("solved",R(initial=V("initial"),frames=Call("motion.flatten-solver-frames",V("frames")),definitions=V("definitions"),solution=V("actual"),
            collisionGeometry=G(work,"/planned/collisionGeometry"),receiverState=G(work,"/planned/receiverState"),timeUnit=C("s"),
            failed=G(work,"/failed"),converged=V("converged"))),
    ],call("retain-generated-assessment",state,G(nested,"/choice"),
        R(motion=G(work,"/planned/motion"),solved=V("solved"),admission=G(nested,"/admission"),converged=V("converged"),
            eventRequirements=G(work,"/setup/eventRequirements",C(None))))))
    define("advance-proposal",["state"],T(Q("eq",nested,C(None)),
        call("begin-generated-candidate",state),
        T(T(nested_failure,C(True),nested_finished),call("finish-generated-candidate",state),
            Merge(state,R(candidate=Merge(nested,R(work=T(nested_periodic,call("advance-cycle",work),call("advance-solve",work)))))))))
    define("prepared-after-proposals",["state","captured"],L([
        ("candidate",G(state,"/search/current")),
        ("prepared",call("prepared-spatial",Merge(state,R(planned=R(motion=G(V("candidate"),"/motion")),
            setup=Merge(G(state,"/setup"),R(eventRequirements=G(V("candidate"),"/eventRequirements",C(None)))))),V("captured"),G(V("candidate"),"/solved"))),
        ("retry",T(Q("eq",G(V("prepared"),"/eventRequirements",C(None)),C(None)),C(None),
            R(schema=proposal_schema,setup=G(state,"/setup"),candidate=C(None),failed=C(None),
                search=R(trace=G(state,"/search/trace"),current=Merge(V("candidate"),
                    R(solved=C(None),mechanicalConverged=C(True)))))))],
        Merge(V("prepared"),R(correctionSearch=G(state,"/search/trace"),retryProposal=V("retry")))))
    define("render",["state","time"],invoke("spatial_render",R(scene=G(state,"/animated"),extent=C([width,height]),
        collisionGeometry=G(state,"/solved/collisionGeometry"),view=Merge(G(state,"/view"),R(animation=C(0),
            time={"op":"rational","value":V("time"),"float":True},cameraSourceTime=V("time"),loopAnimation=C(False),
            nativeStyleProjection=Call("spatial.style.project-at",G(state,"/style",C(None)),V("time")))))))
    define("step",["state","scope","captured","taskContext"],L([
        ("index",Len(G(state,"/frames"))),
        ("time",rat(G(state,"/motion/duration"),V("index"),G(state,"/frameCount"))),
        ("rendered",call("render",state,V("time"))),
        ("styleObservation",Call("spatial.style.observe-frame",G(state,"/style",C(None)),V("time"),V("rendered"))),
        ("png",invoke("spatial_frame_png",R(media=R(width=C(width),height=C(height),frames=List(G(V("rendered"),"/rgba")))))),
        ("name",Concat(C("spatial-frame-"),{"op":"digest","domain":"owned-spatial-frame-journal-key/v1",
            "value":R(scope=V("scope"),index=V("index"))})),
        ("id",Call("identity",C(namespace),G(V("captured"),"/seed"),R(scope=V("scope"),name=V("name")))),
        ("journalName",Concat(C(namespace),C("@"),G(context,"/entry/revision"),C("/"),V("id"))),
        ("construction",Call("identity",C(namespace),G(V("captured"),"/seed"),R(role=C("construction"),
            scope=R(operation=C(operation),revision=G(V("captured"),"/revision"),input=V("captured"))))),
        ("artifact",R(id=V("id"),construction=V("construction"),
            bytes=G(V("png"),"/bytes"),mime=G(V("png"),"/mime"),sha256=G(V("png"),"/sha256"),filename=Concat(V("name"),C(".png")),
            taskArtifactName=V("journalName"),nativeRole=C("retained-native-spatial-frame"))),
        ("updated",Merge(state,R(frames=Concat(G(state,"/frames"),List(R(index=V("index"),time=V("time"),name=V("journalName"),
            sha256=G(V("png"),"/sha256"),duration=G(state,"/delay"),
            nativeStyleObservation=V("styleObservation"),
            sampledMaterialObservation=G(V("rendered"),"/metadata/sampledMaterialObservation",C(None)),
            sampledSurfacePointObservation=G(V("rendered"),"/metadata/sampledSurfacePointObservation",C(None)))))))),
    ],R(state=V("updated"),artifact=V("artifact"))))
    scene_key_limit=policy.get("maximumConventionalSceneKeys")
    scene_key_admitted=C(True) if scene_key_limit is None else Q("le",V("knots"),C(scene_key_limit))
    define("archive-scene",["state","captured","taskContext"],L([
        ("knots",Len(G(state,"/animated/timeline/times"))),
        ("encoded",T(Q("ne",G(state,"/animated/timeline/coordinateProofBinding/expressionPoseComponents",C(None)),C(None)),
            R(state=C("unavailable"),status=R(reason=C("portable-glb-does-not-encode-the-verified-original-expression-trajectory")),artifact=C(None)),
            T(scene_key_admitted,invoke("spatial_glb",R(media=Merge(G(state,"/animated"),
                R(explicitNativeViewLighting=G(state,"/view/lighting",C(None)),
                    explicitNativeViewCamera=R(camera=G(state,"/view/camera",C(None)),width=C(width),height=C(height),
                        background=G(state,"/view/background",C(None)),
                        dolly=G(state,"/view/cameraDolly",C(None))))))),
            R(state=C("unavailable"),status=R(reason=C("native-key-count-exceeds-the-owned-long-output-grant")),artifact=C(None))))),
        ("available",Q("eq",G(V("encoded"),"/state"),C("available"))),
        ("identityScope",R(operation=C(operation),revision=G(V("captured"),"/revision"),input=V("captured"))),
        ("id",Call("identity",C(namespace),G(V("captured"),"/seed"),
            R(scope=V("identityScope"),role=C("alternate-export"),format=C("glb")))),
        ("construction",Call("identity",C(namespace),G(V("captured"),"/seed"),
            R(scope=V("identityScope"),role=C("construction")))),
        ("name",Concat(C(namespace),C("@"),G(context,"/entry/revision"),C("/"),V("id"))),
        ("pin",T(V("available"),R(id=V("id"),name=V("name"),sha256=G(V("encoded"),"/artifact/sha256")),C(None))),
        ("artifact",T(V("available"),R(id=V("id"),taskArtifactName=V("name"),
            construction=V("construction"),nativeRole=C("retained-native-spatial-glb"),
            bytes=G(V("encoded"),"/artifact/bytes"),mime=G(V("encoded"),"/artifact/mime"),
            sha256=G(V("encoded"),"/artifact/sha256"),filename=C("Asterion-output.glb")),C(None))),
    ],R(state=Merge(state,R(conventionalScene=R(state=G(V("encoded"),"/state"),
        status=G(V("encoded"),"/status"),pin=V("pin")))),artifact=V("artifact"))))
    handles=G(context,"/artifacts/artifacts")
    prior_artifacts=G(context,"/nativeState/artifacts",C([]))
    frame=V("frame")
    # The native codec performs bounded exact authenticated roster lookup
    # for the complete ordered frame manifest, including Ugoira output.
    bound=R(index=G(frame,"/index"),duration=G(frame,"/duration"),
        journal=R(name=G(frame,"/name"),sha256=G(frame,"/sha256")))
    payload=R(width=C(width),height=C(height),frameCount=G(state,"/frameCount"),duration=G(state,"/motion/duration"),native3D=C(True),complete=C(True))
    construction=R(scene=G(state,"/animated"),retainedE03Scene=G(state,"/scene/nativeRetainedScene",C(None)),mechanicalPlan=G(state,"/motion"),mechanicalResult=G(state,"/solved"),
        view=G(state,"/view"),frameJournal=G(state,"/frames"),motionVerification=V("verified"),
        themeBinding=G(state,"/themeBinding",C(None)),
        spatialEvents=G(state,"/spatialEvents",C(None)),nativeStyleObservations=V("styleObservations"),
        nativeStyleBinding=Call("spatial.style.binding",G(V("captured"),"/nativeSpatialStyle",C(None))),
        correctionSearch=G(state,"/correctionSearch",C([])),
        conventionalEncoding=G(V("encoded"),"/metadata"),playback=V("loop"),
        alternateExportStatus=R(glb=G(state,"/conventionalScene")),
        terminalMaterialObservation=G(V("terminal"),"/metadata/sampledMaterialObservation",C(None)),
        terminalSurfacePointObservation=G(V("terminal"),"/metadata/sampledSurfacePointObservation",C(None)),
        spatialRevision=R(schema=C("asterion.spatial-animation-native-state/1"),producer=C(operation),restScene=G(state,"/scene"),
            motionPins=Map(G(state,"/observations"),G(V("item"),"/pin")),correction=G(state,"/verifiedEdit")),
        empiricalAcceptance=C("pending"))
    final=native_result("E04",namespace,plan,payload=payload,construction=construction,encoded=V("encoded"),format_=G(V("encoded"),"/format"),medium="media:animation")
    primary_objects=G(V("final"),"/objects")
    alternate=R(format=C("glb"),resource=G(state,"/conventionalScene/pin/id"),filename=C("Asterion-output.glb"))
    objects=T(V("hasAlternate"),Map(primary_objects,L([
        ("payload",G(V("item"),"/payload")),
    ],T(Q("eq",G(V("item"),"/id"),At(G(V("final"),"/outputs"),C(0))),
        Merge(V("item"),R(payload=Merge(V("payload"),R(exports=Concat(G(V("payload"),"/exports"),List(alternate)))))),
        V("item"))),"item"),primary_objects)
    pin=V("alternatePin")
    source_artifact=V("item")
    matched_handles=Filter(handles,Both(
        Q("eq",G(source_artifact,"/name"),G(pin,"/name")),
        Q("eq",G(source_artifact,"/sha256"),G(pin,"/sha256"))))
    matched_artifacts=Filter(prior_artifacts,Both(
        Q("eq",G(source_artifact,"/id"),G(pin,"/id")),
        Q("eq",G(source_artifact,"/sha256"),G(pin,"/sha256"))))
    checked_alternate=T(V("hasAlternate"),
        Both(Q("eq",Len(matched_handles),C(1)),Q("eq",Len(matched_artifacts),C(1))),
        Q("eq",pin,C(None)))
    requested_style=G(state,"/style",C(None))
    selected_frames=Filter(G(state,"/frames"),
        Q("ne",G(V("item"),"/nativeStyleObservation",C(None)),C(None)))
    retained_style=Map(selected_frames,G(V("item"),"/nativeStyleObservation"))
    style_clocks=G(requested_style,"/times")
    exact_style_journal=Both(Q("eq",Len(retained_style),Len(style_clocks)),
        Q("eq",Len({"op":"unique","value":Map(retained_style,G(V("item"),"/clock"))}),Len(style_clocks)),
        Q("eq",Len(Filter(selected_frames,Both(
            Q("in",G(V("item"),"/time"),style_clocks),
            Q("eq",G(V("item"),"/nativeStyleObservation/clock"),G(V("item"),"/time"))))),Len(style_clocks)))
    define("finish",["state","captured","taskContext"],L([
        ("styleObservations",Require(T(Q("eq",requested_style,C(None)),
            Q("eq",Len(retained_style),C(0)),exact_style_journal),retained_style,
            "authenticated-K04-observations-exactly-cover-emitted-requested-frames")),
        ("initial",call("render",state,C({"numerator":0,"denominator":1}))),
        ("initialPng",invoke("spatial_frame_png",R(media=R(width=C(width),height=C(height),frames=List(G(V("initial"),"/rgba")))))),
        ("sameInitial",Require(Both(Q("eq",G(V("initialPng"),"/sha256"),G(At(G(state,"/frames"),C(0)),"/sha256")),
            Q("eq",G(V("initial"),"/metadata/sampledMaterialObservation",C(None)),
                G(At(G(state,"/frames"),C(0)),"/sampledMaterialObservation",C(None))),
            Q("eq",G(V("initial"),"/metadata/sampledSurfacePointObservation",C(None)),
                G(At(G(state,"/frames"),C(0)),"/sampledSurfacePointObservation",C(None)))),
            C(True),"actual-cycle-start-matches-the-retained-first-frame")),
        ("terminal",call("render",state,G(state,"/motion/duration"))),
        ("verified",Call("motion.verify.spatial",G(state,"/scene"),G(state,"/motion"),G(state,"/solved"),G(state,"/observations"),
            R(start=G(V("initial"),"/rgba"),end=G(V("terminal"),"/rgba")),
            R(namespace=C(namespace),revision=G(V("captured"),"/revision"),operation=C(operation)))),
        ("allMotions",Require(Both(G(V("verified"),"/complete"),G(V("verified"),"/coherent")),C(True),
            "all-selected-Motion-obligations-over-the-actual-retained-spatial-path")),
        ("loop",Call("animation.loop",T(single_pass,C("once"),G(V("captured"),"/playback",C("auto"))),Both(G(state,"/motion/periodic"),
            Q("eq",G(V("initial"),"/rgba"),G(V("terminal"),"/rgba")),
            Call("spatial.materials.loop",G(state,"/animated/timeline/materialChannels",C(None)),V("initial"),V("terminal")),
            Call("spatial.probes.loop",V("initial"),V("terminal"))))),
        ("frameManifest",R(media=R(schema=C("asterion.native-animation-frames/1"),width=C(width),height=C(height),
            frames=Map(G(state,"/frames"),bound,"frame"),plays=T(G(V("loop"),"/repeat"),C(0),C(1))))),
        ("encoded",T(mov,invoke("spatial_frames_mov",V("frameManifest")),
            T(ugoira,invoke("spatial_frames_ugoira",V("frameManifest")),invoke("spatial_frames_apng",V("frameManifest"))))),
        ("hasAlternate",Q("eq",G(state,"/conventionalScene/state"),C("available"))),
        ("alternatePin",G(state,"/conventionalScene/pin")),
        ("alternateVerified",Require(checked_alternate,C(True),"exact-retained-independent-spatial-glb-artifact")),
        ("final",_request(final,V("captured"))),
    ],Merge(V("final"),R(objects=objects,artifacts=Concat(G(V("final"),"/artifacts"),prior_artifacts)))))
    staged=Q("eq",G(state,"/schema"),solve_schema)
    periodic=Q("eq",G(state,"/schema"),cycle_schema)
    generated=Q("eq",G(state,"/schema"),proposal_schema)
    staged_done=Q("eq",Len(G(state,"/frames")),Len(G(state,"/planned/motion/steps")))
    next_state=G(V("step"),"/state")
    stage=L([
        ("scope",scope),
        ("captured",request),
        ("state",T(first,call("initialize",V("captured")),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.spatial-render-continuation/1")),
            Q("eq",G(prior,"/scope"),V("scope")),Q("in",G(prior,"/spatial/schema"),List(render_schema,solve_schema,cycle_schema,proposal_schema)),
            T(Q("eq",G(prior,"/spatial/schema"),solve_schema),
                Both(Q("eq",Len(G(prior,"/spatial/frames")),Len(G(prior,"/spatial/definitions"))),
                    Q("le",Len(G(prior,"/spatial/frames")),Len(G(prior,"/spatial/planned/motion/steps")))),
                T(Q("eq",G(prior,"/spatial/schema"),cycle_schema),G(prior,"/spatial/planned/controlReady"),
                    T(Q("eq",G(prior,"/spatial/schema"),proposal_schema),
                        Both(Q("le",Len(G(prior,"/spatial/search/trace",C([]))),C(correction_steps)),
                            T(Q("eq",G(prior,"/spatial/candidate"),C(None)),C(True),
                                T(Q("eq",G(prior,"/spatial/candidate/work/schema"),cycle_schema),
                                    G(prior,"/spatial/candidate/work/planned/controlReady"),
                                    Both(Q("eq",G(prior,"/spatial/candidate/work/schema"),solve_schema),
                                        Q("eq",Len(G(prior,"/spatial/candidate/work/frames")),Len(G(prior,"/spatial/candidate/work/definitions"))),
                                        Q("le",Len(G(prior,"/spatial/candidate/work/frames")),Len(G(prior,"/spatial/candidate/work/planned/motion/steps"))))))),
                        Both(Q("le",Len(G(prior,"/spatial/frames")),G(prior,"/spatial/frameCount")),
                            T(Q("eq",G(prior,"/spatial/eventRequirements"),C(None)),
                                Both(G(prior,"/spatial/eventsReady"),Q("eq",Len(G(prior,"/spatial/eventProofs")),C(0))),
                                Both(Q("le",Len(G(prior,"/spatial/eventProofs")),Len(G(prior,"/spatial/eventRequirements"))),
                                    Q("eq",G(prior,"/spatial/eventsReady"),
                                        Q("eq",Len(G(prior,"/spatial/eventProofs")),Len(G(prior,"/spatial/eventRequirements")))),
                                    T(Q("gt",Len(G(prior,"/spatial/frames")),C(0)),G(prior,"/spatial/eventsReady"),C(True))))))))),G(prior,"/spatial"),
            "authenticated-exact-spatial-trajectory-and-frame-coverage"))),
        ("retainedE03Pin",G(state,"/scene/nativeRetainedScene",G(state,"/setup/scene/nativeRetainedScene",C(None)))),
        ("retainedE03Use",T(Both(Q("ne",prior,C(None)),Q("ne",G(V("captured"),"/retainedSceneSource",C(None)),C(None))),
            Call("retained-scene.renew",G(V("captured"),"/retainedSceneSource"),V("retainedE03Pin")),C(True))),
        ("rasterReady",Both(Q("ne",prior,C(None)),T(Q("eq",G(state,"/schema"),render_schema),
            Both(G(state,"/eventsReady"),Q("eq",Len(G(state,"/frames")),G(state,"/frameCount"))),C(False)))),
        ("archivePending",Both(V("rasterReady"),Q("eq",G(state,"/conventionalScene",C(None)),C(None)))),
        ("complete",Both(V("rasterReady"),Q("ne",G(state,"/conventionalScene",C(None)),C(None)))),
        ("step",T(first,R(state=state,artifact=C(None)),T(V("complete"),R(state=state,artifact=C(None)),
            T(V("archivePending"),call("archive-scene",state,V("captured"),context),
            T(staged,R(state=T(staged_done,call("render-state",V("captured"),call("prepared-after-solve",state,V("captured"))),
                call("advance-solve",state)),artifact=C(None)),
                T(periodic,R(state=T(Q("eq",G(state,"/solved"),C(None)),call("advance-cycle",state),
                        call("render-state",V("captured"),call("prepared-after-cycle",state,V("captured")))),artifact=C(None)),
                    T(generated,R(state=T(G(state,"/search/current/converged",C(False)),
                            T(Call("motion.event-schedule",G(state,"/search/current/motion"),G(state,"/setup/eventRequirements",C(None))),
                                call("render-state",V("captured"),call("prepared-after-proposals",state,V("captured"))),
                                call("reject-provisional-event-candidate",state,
                                    R(complete=C(False),state=C("candidate-missing-exact-enrolled-event-clock")),C(None))),
                            call("advance-proposal",state)),artifact=C(None)),
                        T(G(state,"/eventsReady"),call("step",state,V("scope"),V("captured"),context),
                            R(state=call("advance-event-verification",state),artifact=C(None)))))))))),
        ("failure",G(next_state,"/failed",C(None))),
        ("next_solver",Q("eq",G(next_state,"/schema"),solve_schema)),
        ("next_periodic",Q("eq",G(next_state,"/schema"),cycle_schema)),
        ("next_generated",Q("eq",G(next_state,"/schema"),proposal_schema)),
        ("result",T(V("complete"),call("finish",state,V("captured"),context),
            R(state=T(Q("eq",V("failure"),C(None)),C("spatial-animation-in-progress"),
                    G(V("failure"),"/state",C("mechanical-frontier-unresolved"))),
                mechanicalFailure=V("failure"),objects=C([]),outputs=C([]),
                artifacts=T(Q("eq",G(V("step"),"/artifact"),C(None)),prior_artifacts,Concat(prior_artifacts,List(G(V("step"),"/artifact")))),
                completedFrames=T(Q("eq",G(next_state,"/schema"),render_schema),Len(G(next_state,"/frames")),C(0)),
                completedSpatialEventSequences=Len(G(next_state,"/eventProofs",C([]))),
                completedMechanicalSteps=T(V("next_solver"),Len(G(next_state,"/frames")),
                    T(V("next_generated"),Len(G(next_state,"/candidate/work/frames",G(next_state,"/candidate/work/frontier/replay/frames",C([])))),
                        Len(G(next_state,"/frontier/replay/frames",G(next_state,"/solved/frames",C([])))))),
                completedShootingIterations=T(V("next_periodic"),Len(G(next_state,"/frontier/trace",G(next_state,"/solved/trace",C([])))),
                    Len(G(next_state,"/solved/solution/trace",C([])))),
                completedCorrectionTrials=T(V("next_generated"),Len(G(next_state,"/search/trace",C([]))),
                    Len(G(next_state,"/correctionSearch",C([])))),
                totalFrames=G(V("captured"),"/frameCount")))),
    ],R(protocol=C("asterion.continuation/1"),
        status=T(Q("ne",V("failure"),C(None)),C("failed"),T(V("complete"),C("completed"),C("yielded"))),
        phase=T(V("complete"),C("encoded-complete-spatial-animation"),T(V("archivePending"),C("retained-native-spatial-alternate"),
            T(V("next_solver"),C("retained-native-solver-step"),
            T(V("next_periodic"),T(Q("eq",G(next_state,"/solved"),C(None)),
                    T(Q("eq",G(next_state,"/frontier/replay",C(None)),C(None)),C("retained-periodic-shooting-iterate"),
                        C("retained-periodic-verified-interval")),C("retained-periodic-verified-trajectory")),
                T(V("next_generated"),T(Q("eq",G(next_state,"/candidate",C(None)),C(None)),
                        C("retained-generated-spatial-assessment"),C("retained-generated-spatial-candidate-interval")),
                    T(Q("eq",G(V("step"),"/artifact"),C(None)),
                        T(Q("gt",Len(G(next_state,"/eventProofs",C([]))),Len(G(state,"/eventProofs",C([])))),
                            C("retained-independently-checked-spatial-event"),C("retained-native-trajectory")),
                        C("retained-one-spatial-frame"))))))),
        nativeState=V("result"),continuation=T(Both(Q("eq",V("failure"),C(None)),Q("eq",V("complete"),C(False))),
            R(schema=C("asterion.spatial-render-continuation/1"),scope=V("scope"),spatial=next_state),C(None)),
        retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(context,"/authenticated"),C(True)),Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(context,"/entry/namespace"),C(namespace)),Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),
        Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authentic,stage,"live-host-authenticated-spatial-animation-task")),functions)
