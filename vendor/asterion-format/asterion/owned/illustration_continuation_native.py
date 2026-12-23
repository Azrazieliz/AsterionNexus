"""Authenticated continuation of actual anatomical drawing computation.

Numerical states, visibility fragments, contour intervals and constructed
strokes survive interruption. Every resumed stage continues the same owned
equations against the same source revision, request and dependency vector.
Candidate rejection remains distinct from exhaustion and global infeasibility.
"""
from __future__ import annotations

from .contracts import OwnedFault
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Concat,Both,Either,Require,Entries,Obj,Program
from .production_native import uuid_functions,value_functions,native_invocation,native_result,scoped_request
from .construction_native import native_functions,condition_bindings
from .visual_knowledge_native import visual_knowledge_functions,clinical_morphology_functions,clinical_decoder_binding
from .illustration_native import drawing_profile,drawing_functions
from .visual_tiling_native import _request


def continuation_policy(drawing):
    value=drawing.get("continuation")
    if not isinstance(value,dict) or set(value)!={"maximumStepsPerActivation","maximumRetainedPrimitives"} or any(type(n) is not int or n<=0 for n in value.values()):
        raise OwnedFault("invalid_resource_profile","Analytic continuation requires explicit activation work and retained primitive bounds")
    return dict(value)


def drawing_task_program(namespace,plan,operations):
    p=drawing_profile(plan["drawing_profile"]);policy=continuation_policy(p)
    entries={key:operations[name] for key,name in plan["entries"].items()}
    if not {"context","drawing","drawing_export"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Native drawing continuation requires its actual source decoder and conventional raster encoder")
    call=lambda name,*args:Call("drawing.task."+name,*args)
    request=call("request");captured=I("/request");context=V("taskContext");state=V("state")
    functions={**uuid_functions(),**value_functions(),**native_functions(namespace,plan,entries),**drawing_functions(p,plan["extent"]),**visual_knowledge_functions(direct_theme="drawing"),**clinical_morphology_functions(namespace)}
    # Numerical helpers originally consume the ordinary request. They read
    # this same captured request when called from a durable task activation.
    if "drawing_pixel_decode" in entries:
        from .illustration_character_mark_native import character_mark_functions
        functions.update(character_mark_functions(namespace,entries,p))
    functions=_request(functions,request)
    define=lambda name,args,body:functions.update({"drawing.task."+name:{"parameters":args,"body":body}})
    defaults={name:T(Q("eq",G(captured,"/"+name,C(None)),C(None)),C(value),G(captured,"/"+name)) for name,value in plan["request_defaults"].items()}
    define("request",[],Merge(captured,R(**defaults)))
    invoke=lambda name,inputs:_request(G(native_invocation(namespace,entries[name],inputs),"/result"),request)
    solver_context=G(request,"/task",C({}));protected=G(request,"/protectedFeatures",C([]))
    bounded=lambda rows:Require(Q("le",Len(rows),C(policy["maximumRetainedPrimitives"])),rows,"actual-drawing-retained-primitive-grant")
    remove=lambda value,fields:Obj(Filter(Entries(value),{"op":"not","value":Q("in",At(V("item"),C(0)),C(fields))}))
    scope={"op":"digest","domain":"owned-authenticated-analytic-drawing/v1","value":R(entry=G(context,"/entry"),request=request,
        context=G(context,"/context"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),policy=C(policy),numericPolicy=G(context,"/numericPolicy"))}
    # An already retained editable drawing continues through its own exact
    # geometry. The learned proposal decoder is needed only for a new proposal.
    learned=L([("encoded",invoke("context",R(text=G(request,"/instruction")))),
        ("construction_context",Call("construction.context",
            T(Q("eq",V("clinicalMorphology"),C(None)),G(V("visual_knowledge"),"/native"),
                R(base=G(V("visual_knowledge"),"/native"),clinicalMorphology=G(V("clinicalMorphology"),"/conditioning"))),
            G(V("encoded"),"/context"),G(V("encoded"),"/mask"))),
        ("encoded",Merge(V("encoded"),R(context=G(V("construction_context"),"/context"),mask=G(V("construction_context"),"/mask")))),
        ("decoderInputs",R(context_tensor=G(V("encoded"),"/context"),context_mask=G(V("encoded"),"/mask"))),
        ("decoderReply",native_invocation(namespace,entries["drawing"],V("decoderInputs"))),
        ("clinicalDecoderBinding",clinical_decoder_binding(namespace,entries["drawing"],V("clinicalMorphology"),V("decoderInputs"),V("decoderReply")))],
        Merge(G(V("decoderReply"),"/result"),R(sourceNativeConstruction=G(V("construction_context"),"/retained"),
            clinicalDecoderBinding=V("clinicalDecoderBinding"))))
    supplied=G(request,"/nativeDrawing",C(None))
    initial=L([("visual_knowledge",Call("visual.knowledge",request)),
        ("clinicalMorphology",Call("visual.clinical.morphology",request)),
        ("drawingSource",Require(Both(Q("eq",G(V("visual_knowledge"),"/physical"),C(None)),
            Either(Q("eq",V("clinicalMorphology"),C(None)),Both(Q("eq",supplied,C(None)),
                Q("eq",G(V("visual_knowledge"),"/drawing"),C(None)),Q("eq",G(request,"/nativeCharacterMark",C(None)),C(None)))),
            Either(Q("eq",G(V("visual_knowledge"),"/drawing"),C(None)),Q("eq",supplied,C(None)))),
            T(Q("ne",G(V("visual_knowledge"),"/drawing"),C(None)),G(V("visual_knowledge"),"/drawing"),supplied),
            "one-actual-native-drawing-authority-and-no-incompatible-physical-scene")),
        ("decoded",T(Q("eq",V("drawingSource"),C(None)),learned,
            R(complete=C(True),values=List(R(value=V("drawingSource"),tokens=C([]))),sourceNativeConstruction=G(V("visual_knowledge"),"/native")))),
        ("proposals",Require(Both(G(V("decoded"),"/complete"),Q("gt",Len(G(V("decoded"),"/values")),C(0)),Q("le",Len(G(V("decoded"),"/values")),C(p["maximumCandidates"]))),
            G(V("decoded"),"/values"),"complete-bounded-actual-drawing-proposal-domain"))],
        R(schema=C("asterion.analytic-drawing-task-state/1"),phase=C("candidate"),candidate=C(0),proposals=V("proposals"),trials=C([]),
            sourceNativeConstruction=G(V("decoded"),"/sourceNativeConstruction"),knowledgeCooperation=G(V("visual_knowledge"),"/retained"),
            clinicalMorphologyEvidence=V("clinicalMorphology"),clinicalDecoderBinding=G(V("decoded"),"/clinicalDecoderBinding",C(None)),
            current=C(None),native=C(None),chosen=C(None),styleInvocation=C(None),authority=C([])))
    define("initialize",[],initial)
    editable_valid=T(Q("eq",V("editable"),C(None)),C(True),Both(Q("eq",Len({"op":"unique","value":V("editable")}),Len(V("editable"))),
        Q("eq",Len(Filter(V("editable"),Q("in",V("item"),Map(G(V("candidateState"),"/parameters"),G(V("parameter"),"/id"),"parameter")))),Len(V("editable")))))
    locked=Map(G(V("candidateState"),"/parameters"),Merge(V("item"),R(locked=T(Q("eq",V("editable"),C(None)),G(V("item"),"/locked",C(False)),
        Either(G(V("item"),"/locked",C(False)),{"op":"not","value":Q("in",G(V("item"),"/id"),V("editable"))})))))
    prepared=L([("candidateState",Call("drawing.admit",G(V("proposal"),"/value"))),("editable",G(request,"/editableParameters",C(None))),
        ("editable",Require(editable_valid,V("editable"),"selective-drawing-correction-needs-exact-existing-parameter-identities")),
        ("candidateState",Call("drawing.admit",Merge(V("candidateState"),R(constraints=Concat(G(V("candidateState"),"/constraints"),G(request,"/drawingConstraints",C([]))),parameters=locked))))],
        R(proposal=V("proposal"),state=V("candidateState"),iterate=Call("drawing.solve/begin-bound",V("candidateState"),solver_context)))
    define("prepare-candidate",["proposal"],prepared)
    candidate=T(Q("ge",G(state,"/candidate"),Len(G(state,"/proposals"))),Merge(state,R(phase=C("select"))),L([
        ("proposal",At(G(state,"/proposals"),G(state,"/candidate"))),
        ("attempt",{"op":"attempt","value":call("prepare-candidate",V("proposal"))})],
        T(G(V("attempt"),"/accepted"),Merge(state,R(phase=C("solve"),current=G(V("attempt"),"/value"))),
            Merge(state,R(candidate=Z("add",G(state,"/candidate"),C(1)),trials=Concat(G(state,"/trials"),List(R(proposal=V("proposal"),
                solution=R(state=C("unresolved-native-domain"),failure=G(V("attempt"),"/error")),geometricVisibility=R(accepted=C(False),rows=C([]))))))))))
    define("candidate",["state"],candidate)
    solving=L([("current",G(state,"/current")),("iterate",G(V("current"),"/iterate"))],
        T(Either(G(V("iterate"),"/stopped"),Q("ge",G(V("iterate"),"/iterations"),C(p["solver"]["iterations"]))),Merge(state,R(phase=C("trial"))),
            Merge(state,R(current=Merge(V("current"),R(iterate=Call("drawing.solve/step-bound",G(V("current"),"/state"),solver_context,V("iterate"))))))))
    define("solve",["state"],solving)
    trial=L([("current",G(state,"/current")),("attempt",{"op":"attempt","value":L([
        ("solution",Call("drawing.solve/finish-bound",G(V("current"),"/state"),solver_context,G(V("current"),"/iterate"))),
        ("visibility",T(Q("eq",G(V("solution"),"/state"),C("native-hard-obligations-satisfied")),
            Call("drawing.paint.visibility",G(V("solution"),"/native"),G(request,"/visibilityChecks",C([]))),R(accepted=C(False),rows=C([]))))],
        Merge(V("current"),R(solution=remove(V("solution"),["native"]),geometricVisibility=V("visibility"))))})],
        Merge(state,R(phase=C("candidate"),candidate=Z("add",G(state,"/candidate"),C(1)),current=C(None),trials=Concat(G(state,"/trials"),List(
            T(G(V("attempt"),"/accepted"),G(V("attempt"),"/value"),Merge(V("current"),R(solution=R(state=C("unresolved-native-domain"),failure=G(V("attempt"),"/error")),
                geometricVisibility=R(accepted=C(False),rows=C([]))))))))))
    define("trial",["state"],trial)
    selected=L([("feasible",Filter(G(state,"/trials"),Both(Q("eq",G(V("item"),"/solution/state"),C("native-hard-obligations-satisfied")),G(V("item"),"/geometricVisibility/accepted")))),
        ("feasible",{"op":"sort","order":"numeric","value":V("feasible"),"key":G(V("item"),"/solution/verification/softCost")})],
        T(Q("eq",Len(V("feasible")),C(0)),Merge(state,R(phase=C("unresolved"))),L([
            ("feasible",Filter(V("feasible"),Q("le",G(V("item"),"/solution/verification/softCost"),A("add",G(At(V("feasible"),C(0)),"/solution/verification/softCost"),C(p["softCostSlack"]))))),
            ("chosen",G(Call("choose",R(complete=C(True),values=Map(V("feasible"),R(value=V("item")))),G(request,"/seed"),G(request,"/deterministic",C(False))),"/value")),
            ("solution",Call("drawing.solve/finish-bound",G(V("chosen"),"/state"),solver_context,G(V("chosen"),"/iterate")))],
            Merge(state,R(phase=C("project-prepare"),chosen=V("chosen"),native=G(V("solution"),"/native"))))))
    define("select",["state"],selected)
    define("project-prepare",["state"],L([("spec",G(request,"/nativeCharacterMark",C(None))),
        ("mounted",T(Q("eq",V("spec"),C(None)),R(native=G(state,"/native"),claim=C(None)),
            Call("drawing.character-mark.mount",V("spec"),G(state,"/native"))))],
        Merge(state,R(phase=C("project"),cursor=C(0),native=G(V("mounted"),"/native"),mountedCharacterMark=G(V("mounted"),"/claim"),
            worldFaces=bounded(Call("drawing.paint.faces",G(V("mounted"),"/native"))),projectedFaces=C([])))))

    project=T(Q("eq",G(state,"/cursor"),Len(G(state,"/worldFaces"))),Merge(state,R(phase=C("paint"),cursor=C(0),regions=C([]))),
        Merge(state,R(cursor=Z("add",G(state,"/cursor"),C(1)),projectedFaces=bounded(Concat(G(state,"/projectedFaces"),
            Call("drawing.paint.project-world-face",At(G(state,"/worldFaces"),G(state,"/cursor")),G(state,"/native/camera")))))))
    define("project",["state"],project)
    paint=T(Q("eq",G(state,"/cursor"),Len(G(state,"/projectedFaces"))),Merge(state,R(phase=C("contour-prepare"),worldFaces=C(None),projectedFaces=C(None),regions=C(None),
        native=Merge(G(state,"/native"),R(regions={"op":"sort","order":"numeric","value":G(state,"/regions"),"key":A("neg",G(V("item"),"/frontCount"))})))),
        Merge(state,R(cursor=Z("add",G(state,"/cursor"),C(1)),regions=bounded(Concat(G(state,"/regions"),Call("drawing.paint.face-regions",G(state,"/native"),
            G(state,"/worldFaces"),G(state,"/projectedFaces"),At(G(state,"/projectedFaces"),G(state,"/cursor"))))))))
    define("paint",["state"],paint)
    contour=lambda name,*args:Call("style.contour.intrinsic-anime-contours."+name,*args)
    define("contour-prepare",["state"],L([("contours",contour("prepare",G(state,"/native"))),
        ("admitted",bounded(G(V("contours"),"/segments")))],Merge(state,R(phase=C("contour"),cursor=C(0),contours=V("contours"),paths=C([]),rayChecks=C([])))))
    contour_step=T(Q("eq",G(state,"/cursor"),Len(G(state,"/contours/segments"))),L([
        ("native",contour("finish",G(state,"/native"),G(state,"/contours"),G(state,"/paths"),G(state,"/rayChecks")))],
        Merge(state,R(phase=C("curve"),cursor=C(0),native=V("native"),contours=C(None),paths=C(None),rayChecks=C(None),originalPaths=G(V("native"),"/paths"),curves=C([])))),
        L([("paths",contour("segment-paths",G(state,"/contours/camera"),At(G(state,"/contours/segments"),G(state,"/cursor")),G(state,"/contours/occluders"))),
            ("checks",contour("verify-paths",G(state,"/contours/camera"),V("paths"),G(state,"/contours/occluders")))],
            Merge(state,R(cursor=Z("add",G(state,"/cursor"),C(1)),paths=bounded(Concat(G(state,"/paths"),V("paths"))),rayChecks=Concat(G(state,"/rayChecks"),V("checks"))))))
    define("contour",["state"],contour_step)
    curve=T(Q("eq",G(state,"/cursor"),Len(G(state,"/originalPaths"))),Merge(state,R(phase=C("curve-select"),originalPaths=C(None),curves=C(None),native=Merge(G(state,"/native"),R(paths=G(state,"/curves"))))),
        Merge(state,R(cursor=Z("add",G(state,"/cursor"),C(1)),curves=Concat(G(state,"/curves"),List(Call("drawing.curve.one",At(G(state,"/originalPaths"),G(state,"/cursor")),G(state,"/originalPaths")))))))
    define("curve",["state"],curve)
    define("curve-select",["state"],L([("native",Call("drawing.paint.select",G(state,"/native")))],Merge(state,R(phase=C("stroke"),cursor=C(0),native=V("native"),strokes=C([])))))
    stroke=lambda name,*args:Call("style.stroke.intrinsic-anime-stroke."+name,*args)
    strokes=T(Q("eq",G(state,"/cursor"),Len(G(state,"/native/paths"))),Merge(state,R(phase=C("style"),strokes=C(None),native=stroke("finish",G(state,"/native"),G(state,"/strokes")))),
        Merge(state,R(cursor=Z("add",G(state,"/cursor"),C(1)),strokes=bounded(Concat(G(state,"/strokes"),stroke("one",At(G(state,"/native/paths"),G(state,"/cursor"))))))))
    define("stroke",["state"],strokes)
    styled=L([("source",G(request,"/styleSource",C(None)))],T(Q("eq",V("source"),C(None)),Merge(state,R(phase=C("authority"),styleInvocation=C(None))),L([
        ("reply",{"op":"native.invoke","request":scoped_request(V("source"),operation=G(V("source"),"/operation"),expectedContract=C("asterion.style.apply/1"),inputs=R(native=G(state,"/native"),protectedFeatures=protected,seed=G(request,"/seed")))})],
        Merge(state,R(phase=C("authority"),native=Require(Both(Q("eq",G(V("reply"),"/result/receiverModified"),C(False)),Q("eq",G(V("reply"),"/result/protectedFeatures"),protected)),G(V("reply"),"/result/native"),"actual-native-Art-Style-protected-feature-cooperation"),styleInvocation=R(source=V("source"),receipt=remove(V("reply"),["result"]),
            result=remove(G(V("reply"),"/result"),["native"]),nativeDigest={"op":"digest","domain":"actual-styled-drawing/v1","value":G(V("reply"),"/result/native")}))))))
    define("style",["state"],styled)
    authority=L([("sourceSolution",Call("drawing.solve/finish-bound",G(state,"/chosen/state"),solver_context,G(state,"/chosen/iterate"))),
        ("checks",Map(G(request,"/authorityChecks",C([])),L([("reply",{"op":"native.invoke","request":scoped_request(G(V("check"),"/source"),
        operation=G(V("check"),"/source/operation"),inputs=R(native=G(state,"/native"),construction=V("sourceSolution"),protectedFeatures=protected))})],
        R(source=G(V("check"),"/source"),reply=V("reply"),accepted=Q("eq",At(G(V("reply"),"/result"),G(V("check"),"/acceptedRole")),C(True)))),"check")),
        ("admitted",Require(Q("eq",Len(Filter(V("checks"),G(V("item"),"/accepted"))),Len(V("checks"))),C(True),"actual-foreign-native-identity-authority-rejected-drawing"))],
        Merge(state,R(phase=C("export"),authority=V("checks"))))
    define("authority",["state"],authority)
    dispatch=state
    for phase in reversed(("candidate","solve","trial","select","project-prepare","project","paint","contour-prepare","contour","curve","curve-select","stroke","style","authority")):
        dispatch=T(Q("eq",G(state,"/phase"),C(phase)),call(phase,state),dispatch)
    define("advance",["state"],Require(Q("in",G(state,"/phase"),C(["candidate","solve","trial","select","project-prepare","project","paint","contour-prepare","contour","curve","curve-select","stroke","style","authority","export","unresolved"])),dispatch,"actual-drawing-continuation-phase"))
    construction=R(native=G(state,"/native"),trials=G(state,"/trials"),selected=G(state,"/chosen"),styleInvocation=G(state,"/styleInvocation"),authorityInvocations=G(state,"/authority"),
        sourceNativeConstruction=G(state,"/sourceNativeConstruction"),knowledgeCooperation=G(state,"/knowledgeCooperation"),
        clinicalMorphologyEvidence=G(state,"/clinicalMorphologyEvidence",C(None)),
        clinicalDecoderBinding=G(state,"/clinicalDecoderBinding",C(None)),
        protectedFeatures=protected,independentAnatomyAppearanceAcceptance=C("pending"),continuationScope=V("scope"))
    final=native_result("E01",namespace,plan,payload=Merge(G(state,"/native"),R(native2D=C(True),analyticConstruction=C(True),independentOutputVerification=C("pending"))),
        construction=Merge(construction,R(nativeCharacterAttribution=V("nativeCharacterAttribution"))),
        encoded=V("png"),format_="png",medium="media:image")
    unresolved=native_result("E01",namespace,plan,payload=R(state=C("unresolved-analytic-drawing"),globalInfeasibilityProved=C(False),reason=C("No proposed construction satisfied its actual anatomical and declared hard constraints.")),construction=construction)
    finished=T(Q("eq",G(state,"/phase"),C("export")),L([("png",invoke("drawing_export",R(media=G(state,"/native")))),
        ("nativeCharacterAttribution",T(Q("eq",G(request,"/nativeCharacterMark",C(None)),C(None)),C(None),
            Call("drawing.character-mark.observe",G(state,"/mountedCharacterMark"),G(state,"/native"),V("png"))))],_request(final,request)),Merge(_request(unresolved,request),R(state=C("unresolved-analytic-drawing"))))
    prior=G(context,"/continuation");first=Q("eq",G(context,"/checkpoint/stage"),C(0));terminal=lambda value:Q("in",G(value,"/phase"),C(["export","unresolved"]))
    stages=L([("scope",scope),("maximumSteps",Require(Both(Q("gt",G(request,"/maximumStageSteps"),C(0)),Q("le",G(request,"/maximumStageSteps"),C(policy["maximumStepsPerActivation"]))),G(request,"/maximumStageSteps"),"actual-drawing-activation-work-grant")),
        ("state",T(first,Require(Q("eq",prior,C(None)),call("initialize"),"first-drawing-activation-has-no-injected-continuation"),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.analytic-drawing-continuation/1")),
            Q("eq",G(prior,"/scope"),V("scope")),Q("eq",G(prior,"/drawing/schema"),C("asterion.analytic-drawing-task-state/1"))),G(prior,"/drawing"),"authenticated-drawing-continuation-scope"))),
        ("complete",Both({"op":"not","value":first},terminal(state))),
        ("next",T(Either(first,V("complete")),state,G({"op":"iterate","initial":state,"condition":{"op":"not","value":terminal(V("step"))},
            "body":call("advance",V("step")),"maximum":V("maximumSteps"),"stateName":"step","indexName":"stageStep"},"/state"))),
        ("result",T(V("complete"),finished,R(state=C("incomplete-analytic-drawing"),artifacts=C([]),objects=C([]),outputs=C([]),phase=G(V("next"),"/phase"),
            evaluatedCandidates=Len(G(V("next"),"/trials")),totalCandidates=Len(G(V("next"),"/proposals")),primitiveCursor=G(V("next"),"/cursor",C(0)))))],
        R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),phase=G(V("next"),"/phase"),nativeState=V("result"),
            continuation=T(V("complete"),C(None),R(schema=C("asterion.analytic-drawing-continuation/1"),scope=V("scope"),drawing=V("next"))),retainedArtifacts=C([])))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),Q("eq",G(context,"/entry/namespace"),C(namespace)),Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),
        Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),*[Q("eq",G(context,"/task/"+field),I("/task/"+field)) for field in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],Require(authentic,stages,"live-host-authenticated-analytic-drawing-task")),functions)
