"""Recoverable ordinary E03 production from exact selected depth originals."""
from ..knowledge_providers import (At, Both, C, Call, Concat, Either, Entries, Filter, Fold, G, I, L, Len, List, Map, Merge, Obj,
    Program, Q, R, Range, Require, T, V, Z)
from .geometry_poisson_native import poisson_functions, poisson_policy
from .geometry_surface_native import surface_policy
from .production_native import native_invocation, native_result, resource_functions, scoped_request, uuid_functions, value_functions
from .resolver_native import const, get
from .visual_tiling_native import _request

RESUME="asterion.measured-depth-scene-continuation/1"
FRONTIER="asterion.measured-depth-scene-frontier/1"


def staged_depth_presets(plan):
    """The staged unrigged solver does not replace the ordinary bearing operation."""
    return {name:preset for name,preset in plan.get("direct_depth_presets",{}).items()
        if preset["scope"].get("measuredBearing") is None}


def measured_depth_task_program(namespace,plan,operations):
    entries={name:operations[operation] for name,operation in plan["entries"].items()}
    p=poisson_policy(plan["solid_reconstruction"])
    surface=surface_policy(plan["surface_preparation"])
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**poisson_functions(namespace,plan,entries)}
    context=V("taskContext")
    prior=G(context,"/continuation",C(None))
    first=Q("eq",prior,C(None))
    captured=I("/request")
    request=Merge(C(plan["request_defaults"]),captured)
    identity={"op":"digest","domain":"owned-E03-measured-scene-task/v1",
        "value":R(entry=G(context,"/entry"),request=request,context=G(context,"/context"),
            pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),numeric=G(context,"/numericPolicy"),
            solidPolicy=C(p),surfacePolicy=C(surface))}
    def declare(name,parameters,body):
        functions["depthTask."+name]={"parameters":parameters,"body":body}
    def call(name,*args):
        return Call("depthTask."+name,*args)
    def invoke(name,value):
        return G(native_invocation(namespace,entries[name],value),"/result")
    def roster(value):
        item=V("item")
        return Map(value,R(handle=G(item,"/handle"),sha256=G(item,"/sha256"),resourcePin=G(item,"/resourcePin"),
            color=G(item,"/registeredRgbPresent",Q("ne",G(item,"/value/registeredLinearRgb",C(None)),C(None)))))
    def comparable(old):
        # Earlier automatic tasks have the original handle and digest but
        # no separate resourcePin field. Retain their strict original check.
        row=V("entry")
        return Map(old,R(handle=G(row,"/handle"),sha256=G(row,"/sha256"),color=G(row,"/color")),"entry")
    def same_roster(actual,retained):
        return T(Q("in",C("resourcePin"),{"op":"keys","value":At(retained,C(0))}),Q("eq",actual,retained),
            Q("eq",comparable(actual),comparable(retained)))
    policy=C(p)
    handles=G(V("request"),"/nativeInputs/depth",C([]))
    state=V("state")
    p0=V("planned")
    row=V("row")
    root=G(state,"/plan")
    frontier=G(state,"/roster")
    original_input=V("originals")
    source_rows=G(row,"/depthSources")
    presets=C(staged_depth_presets(plan))
    selected=G(V("request"),"/directDepthPreset",C(None))
    preset=V("preset")
    def registry(value):
        return G(value,"/scope/frameRegistrations",C({}))
    def recheck(handle,pin,size=C(None)):
        query={"op":"native.query","request":scoped_request(handle,operation=const("resourceInfo"),id=get(handle,"/object"))}
        return L([("resource",query)],Require(Both(
            Q("eq",G(V("resource"),"/namespace"),G(pin,"/namespace")),
            Q("eq",G(V("resource"),"/revision"),G(pin,"/revision")),
            Q("eq",G(V("resource"),"/info/sha256"),G(pin,"/sha256")),
            T(Q("eq",size,C(None)),C(True),Q("eq",G(V("resource"),"/info/size"),size))),
            C(True),"live-exact-measured-stage-original-not-revoked-or-replaced"))
    reg=V("frameEnrollment")
    mark=V("calibrationMark")
    aux=V("worldOriginal")
    source_pin=At(V("entry"),C(1))
    root_id=At(V("entry"),C(0))
    def frame_scope(value):
        return R(frame=G(value,"/targetFrame"),component=G(value,"/component"),registeredSubject=G(value,"/registeredSubject"))
    def automatic(value):
        return Q("eq",G(value,"/schema"),C("asterion.depth-rigid-original-feature-registration/1"))
    declare("calibration-identity",["frameEnrollment"],T(automatic(reg),
        Map(Entries(G(reg,"/worldDepthOriginals")),L([
            ("worldOriginal",Call("solid.world-registration-original",source_pin,reg,root_id)),
        ],R(depthSha256=G(reg,"/depthOriginalSha256"),root=root_id,sha256=G(aux,"/sha256"),
            role=G(source_pin,"/role"),sourceGroup=G(aux,"/value/sourceGroup"),
            sourceWork=G(aux,"/value/independentPartition/sourceWork"),
            captureLineage=G(aux,"/value/independentPartition/captureLineage"))),"entry"),
        L([("world",Call("metric.frame-register",reg,frame_scope(reg)))],
            Map(G(V("world"),"/landmarks"),R(depthSha256=G(reg,"/depthOriginalSha256"),
                root=G(mark,"/evidence"),sha256=G(mark,"/sourceMediaSha256"),role=G(mark,"/role"),
                sourceWork=G(mark,"/sourceWork"),sourceGroup=G(mark,"/sourceGroup",C(None)),
                captureLineage=G(mark,"/captureLineage")),"calibrationMark"))))
    declare("calibration-live",["frameEnrollment"],T(automatic(reg),
        Map(Entries(G(reg,"/worldDepthOriginals")),recheck(source_pin,source_pin,G(source_pin,"/encodedBytes")),"entry"),
        Map(Entries(G(reg,"/worldCaptures")),Call("metric.frame-landmark-capture",
            source_pin,frame_scope(reg),root_id),"entry")))
    declare("live",["state","preset"],L([
        ("primaries",Map(frontier,T(Q("in",C("resourcePin"),{"op":"keys","value":V("entry")}),
            recheck(G(V("entry"),"/handle"),G(V("entry"),"/resourcePin")),C(True)),"entry")),
        ("calibration",Map(Entries(registry(preset)),call("calibration-live",At(V("row"),C(1))),"row")),
    ],C(True)))
    declare("regional-sources",["state","row","request","preset"],L([
        ("originals",Call("solid.depth-sources",Map(source_rows,At(handles,V("item"))))),
        ("pinned",Require(same_roster(roster(original_input),Map(source_rows,At(frontier,V("item")))),
            original_input,"depth-task-source-revision-and-hash-changed-between-stages")),
        ("regional",Obj(Filter(Entries(registry(preset)),Q("in",root_id,Map(V("pinned"),G(V("item"),"/sha256"))),"entry"))),
    ],Call("solid.register-direct-depth-frames",V("pinned"),V("regional"))))
    # Signed presets already name their finite domain. Verify each complete
    # original once, then discard its raster before advancing the source
    # roster. Startup needs exact coverage and source authority, not a second
    # fit or concurrent ownership of every scene image.
    indexed=V("indexedOriginal")
    decoded=G(indexed,"/value")
    declare("compact-original",["selectedOriginal"],L([
        ("indexedOriginal",At(Call("solid.depth-sources",List(V("selectedOriginal"))),C(0))),
    ],R(handle=G(indexed,"/handle"),resourcePin=G(indexed,"/resourcePin"),sha256=G(indexed,"/sha256"),
        registeredRgbPresent=Q("ne",G(decoded,"/registeredLinearRgb",C(None)),C(None)),
        value=R(**{key:G(decoded,"/"+key) for key in ("schema","frame","measurementState","depthConvention",
            "imageOrigin","lengthUnit","calibration","width","height","sourceGroup","independentPartition")}))))
    declare("initialize",["request","preset"],L([
        ("inputScope",Require(Both(Q("gt",Len(handles),C(1)),Q("le",Len(handles),C(p["maximumSources"])),
            Q("eq",Len(G(V("request"),"/nativeInputs/source",C([]))),C(0)),
            Q("eq",Len(G(V("request"),"/nativeInputs/geometry",C([]))),C(0))),
            C(True),"measured-scene-task-needs-only-its-signed-original-depth-sources")),
        ("originals",T(Q("eq",preset,C(None)),Call("solid.depth-sources",handles),
            Map(handles,call("compact-original",V("item"))))),
        ("planned",{"op":"geometry.plan-depth-surface","sources":T(Q("eq",preset,C(None)),original_input,
            R(schema=C("asterion.e03-depth-task-preset-source-bank/1"),sources=original_input,preset=preset,
                calibrationOriginals={"op":"fold","value":Entries(registry(preset)),"initial":C([]),
                    "itemName":"row","body":Concat(V("acc"),call("calibration-identity",At(V("row"),C(1))))})),
            "policy":policy}),
    ],R(schema=C(FRONTIER),plan=p0,roster=roster(original_input),completed=C([]),provisional=C(None))))
    bound_row=V("retainedSource")
    identity_pin=G(bound_row,"/resourcePin",G(bound_row,"/handle"))
    public_sources=Map(frontier,R(handle=R(namespace=G(identity_pin,"/namespace"),revision=G(identity_pin,"/revision"),
        object=G(identity_pin,"/object")),sha256=G(bound_row,"/sha256"),color=G(bound_row,"/color")),"retainedSource")
    declare("record",["state","request","preset"],L([
        ("index",Len(G(state,"/completed"))),
        ("row",At(G(root,"/solidReconstruction/components"),V("index"))),
        ("pinned",call("regional-sources",state,row,V("request"),preset)),
        ("localIndex",Range(C(0),Len(source_rows))),
        ("primary",G(row,"/topologySource",C(None))),
        ("localRow",Merge(row,R(depthSources=V("localIndex")),T(Q("eq",V("primary"),C(None)),C({}),
            R(topologySource=At(Require(Q("in",V("primary"),source_rows),
                Filter(V("localIndex"),Q("eq",At(source_rows,V("item")),V("primary"))),
                "depth-task-primary-topology-original-is-missing"),C(0)))))),
        ("new",{"op":"geometry.reconstruct-solid",
            "asset":R(frame=G(root,"/scope/frame"),lengthUnit=C("m"),joints=C([]),materials=List(
                R(id=C("unmeasured-diagnostic-surface"),base_color=Concat(G(root,"/scope/diagnosticLinearRgb",C([.5,.5,.5])),List(C(1.))),
                    metallic=C(0.),roughness=C(1.))),
                components=List(R(id=G(row,"/component"),material=C(0),weights=C([]),joint_indices=C([]))),
                surfaceConstruction=R(components=List(R(component=G(row,"/component"),protectedVertices=C([]),featureEdges=C([]))))),
            "request":R(components=List(V("localRow")),
                calibrationProtection=G(root,"/calibrationProtection",C(None))),"sources":V("pinned"),"policy":policy}),
    ],T(Q("eq",G(V("new"),"/state"),C("reconstructed")),
        Merge(state,R(completed=Concat(G(state,"/completed"),List(V("new"))))),
        Merge(state,R(provisional=Require(Q("eq",G(V("new"),"/state"),C("provisional-hidden-completion")),
            V("new"),"unresolved-measured-reconstruction-cannot-be-published"))))))
    # Do not retain the entire RGB-D collection merely to color one
    # component. Its fitted and check cohorts are independent from other
    # components' radiometry; full native/decoded scene geometry still
    # drives every first-hit, shadow, and angular observation.
    receipt=V("captureReceipt")
    cohort=V("captureCohort")
    source_ordinal=G(receipt,"/source")
    source_binding=V("measuredBinding")
    def admitted_rgb(receipt_):
        return G(At(frontier,G(receipt_,"/source")),"/color")
    def open_cohort(report,heldout_only=False):
        predicate=admitted_rgb(receipt)
        if heldout_only:
            predicate=Both(predicate,Q("eq",G(receipt,"/partition"),C("heldout")))
        return Filter(G(report,"/sources"),predicate,"captureReceipt")
    declare("appearance-cohort",["state","request","measuredBinding","captureCohort"],L([
        ("ordinals",Map(cohort,source_ordinal,"captureReceipt")),
        ("opened",Call("solid.depth-sources",Map(V("ordinals"),At(handles,V("item"))))),
        ("pinned",Require(same_roster(roster(V("opened")),Map(V("ordinals"),At(frontier,V("item")))),
            V("opened"),"bounded-RGB-D-component-must-open-its-exact-native-original-cohort")),
        ("receipts",Map(Range(C(0),Len(cohort)),Merge(At(cohort,V("item")),R(source=V("item"))))),
    ],R(sources=V("pinned"),binding=R(component=G(source_binding,"/component"),sources=V("receipts")))))
    current=V("wholeScene")
    declare("fit-appearance",["state","request","measuredBinding","wholeScene"],L([
        ("cohort",open_cohort(source_binding)),
    ],T(Q("eq",Len(V("cohort")),C(0)),current,L([
        ("local",call("appearance-cohort",state,V("request"),source_binding,V("cohort"))),
    ],G({"op":"geometry.recover-depth-color","asset":current,"policy":policy,
        "reconstruction":R(schema=C("asterion.e03-depth-appearance-component/1"),components=List(G(V("local"),"/binding"))),
        "sources":G(V("local"),"/sources")},"/asset")))))
    proof=V("appearance")
    decoded=V("oneDecodedScene")
    reconstruction=V("reconstruction")
    def carries_optics(appearance):
        return Either(Q("ne",G(appearance,"/directionalGloss",C(None)),C(None)),
            Q("ne",G(appearance,"/uvTexture",C(None)),C(None)),
            Q("gt",Len(G(appearance,"/environmentViews",C([]))),C(0)))
    declare("replay-appearance",["state","request","reconstruction","wholeScene","oneDecodedScene","appearance"],L([
        ("match",Filter(G(reconstruction,"/components"),
            Q("eq",G(V("row"),"/component"),G(proof,"/component")),"row")),
        ("binding",At(Require(Q("eq",Len(V("match")),C(1)),V("match"),
            "independent-RGB-D-replay-belongs-to-one-exact-measured-component"),C(0))),
        ("local",call("appearance-cohort",state,V("request"),V("binding"),open_cohort(V("binding"),True))),
        ("observer",{"op":"geometry.observe-reopened-depth-color","asset":current,"decoded":decoded,
            "witness":R(schema=C("asterion.e03-depth-optical-component-replay/1"),component=G(proof,"/component"),
                sources=G(V("local"),"/sources"),receipts=List(G(V("local"),"/binding")),policy=policy)}),
    ],Require(Both(Q("eq",G(V("observer"),"/decodedSourceSha256"),G(decoded,"/sourceSha256")),
        Q("eq",G(V("observer"),"/observedComponents"),C(1)),
        Q("eq",G(V("observer"),"/actualConventionalGeometryAndOpticalFactorsReplayed"),C(True)),
        Q("eq",G(V("observer"),"/heldoutUsedForFitting"),C(False))),V("observer"),
        "bounded-optical-replay-must-observe-one-component-on-the-exact-final-decoded-scene")))
    def combine_observations(value):
        counters=("heldoutObservations","heldoutAtlasObservations","heldoutEnvironmentObservations")
        return Fold(value,R(observedComponents=C(0),**{name:C([]) for name in counters}),
            R(observedComponents=Z("add",G(V("acc"),"/observedComponents"),G(V("item"),"/observedComponents")),
                **{name:Concat(G(V("acc"),"/"+name),G(V("item"),"/"+name)) for name in counters}))
    final_result=native_result("E03",namespace,plan,
        payload=Merge(V("asset"),R(nativeStateRetained=C(True),reconstructionStatus=C("depth-reconstructed"),independentGeometryVerification=C("pending"))),
        construction=R(asset=V("asset"),surfaceSourceAsset=G(V("reconstruction"),"/asset"),
            surfaceProducer=C(plan["operation"]),surfacePreparation=V("prepared"),surfaceRequirements=V("requirements"),
            solidReconstruction=V("reconstruction"),openDepthEvidence=G(V("reconstruction"),"/openDepthEvidence"),
            closedDepthEvidence=G(V("reconstruction"),"/closedDepthEvidence"),exportVerification=V("verified"),
            capturedAppearance=G(V("asset"),"/extras/asterionCapturedAppearance",C(None)),
            automaticDepthSourcePlan=G(root,"/sourcePlan"),nativeConstruction=G(root,"/scope"),
            depthSources=public_sources,rigRequirements=C({"components":[],"jointAnchors":[],"poses":[]}),
            learnedProposalUsed=C(False),directOriginalDepthConstruction=C(True),
            recoverabilityEvidence=R(taskBound=C(True),scope=V("taskScope"),resumableRegionCount=Len(G(state,"/completed")),
                wholeSceneCalibrationProtection=Q("ne",G(root,"/calibrationProtection",C(None)),C(None)),
                perStageLiveOriginalPinsRechecked=Q("in",C("resourcePin"),{"op":"keys","value":At(frontier,C(0))})),
            empiricalAcceptance=C("pending")),
        encoded=V("encoded"),format_="glb",medium="media:mesh",acquisition_state=C("original_depth_reconstructed_candidate"))
    declare("finish",["state","request","taskScope"],L([
        ("reconstruction",{"op":"geometry.assemble-depth-task","plan":root,
            "pieces":G(state,"/completed"),"policy":policy}),
        ("requirements",G(V("reconstruction"),"/asset/surfaceConstruction")),
        ("prepared",{"op":"geometry.prepare-surface","asset":G(V("reconstruction"),"/asset"),
            "requirements":V("requirements"),"policy":C(surface)}),
        ("mesh",Require(Q("eq",G(V("prepared"),"/state"),C("prepared")),G(V("prepared"),"/asset"),
            "completed-signed-depth-task-must-produce-editable-geometry")),
        ("asset",Fold(G(reconstruction,"/components"),V("mesh"),
            call("fit-appearance",state,V("request"),V("measuredBinding"),V("acc")),"measuredBinding")),
        ("encoded",invoke("export",R(media=V("asset")))),
        ("decoded",invoke("export_decode",R(bytes=G(V("encoded"),"/bytes")))),
        ("baseVerified",Require(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("encoded"),"/sha256")),{
            "op":"geometry.verify-export","asset":V("asset"),"decoded":V("decoded"),"requirements":V("requirements"),
            "policy":C(surface),"openDepthEvidence":G(reconstruction,"/openDepthEvidence"),
            "closedDepthEvidence":G(reconstruction,"/closedDepthEvidence")},
            "ordinary-E03-task-export-must-reopen-its-exact-produced-bytes")),
        ("opticalOwners",Filter(G(V("asset"),"/extras/asterionCapturedAppearance",C([])),
            carries_optics(V("appearance")),"appearance")),
        ("verified",T(Q("eq",Len(V("opticalOwners")),C(0)),V("baseVerified"),L([
            ("receipts",Map(V("opticalOwners"),call("replay-appearance",state,V("request"),reconstruction,
                V("asset"),V("decoded"),V("appearance")),"appearance")),
            ("optical",combine_observations(V("receipts"))),
        ],Require(Q("eq",G(V("optical"),"/observedComponents"),Len(V("opticalOwners"))),
            Merge(V("baseVerified"),R(sampledReopenedDirectionalAppearance=Merge(V("optical"),
                R(schema=C("asterion.e03-reopened-original-directional-material-observation/1"),
                    decodedSourceSha256=G(V("decoded"),"/sourceSha256"),actualConventionalGeometryAndOpticalFactorsReplayed=C(True),
                    heldoutUsedForFitting=C(False),fullSceneObstructionRetained=C(True),
                    scope=C("bounded original component cohorts independently measure the same final whole decoded metric scene"))))),
                    "all-optically-authored-components-have-exact-decoded-heldout-replay")))),
    ],_request(final_result,V("request"))))
    provisional_result=native_result("E03",namespace,plan,payload=R(nativeStateRetained=C(True),
        reconstructionStatus=C("provisional-hidden-completion"),exportAvailable=C(False),
        hiddenCompletionStudies=G(state,"/provisional/hiddenCompletionStudies")),
        construction=R(solidReconstruction=G(state,"/provisional"),depthSources=public_sources,
            empiricalAcceptance=C("pending")),acquisition_state=C("provisional-hidden-completion"))
    declare("withhold",["state","request"],_request(provisional_result,V("request")))
    stage=L([
        ("scope",identity),
        ("request",request),
        ("preset",T(Q("in",selected,C([None,"selected-depth"])),C(None),At(presets,selected))),
        ("state",T(first,call("initialize",V("request"),preset),Require(Both(
            Q("eq",G(prior,"/schema"),C(RESUME)),Q("eq",G(prior,"/scope"),V("scope")),
            Q("eq",G(prior,"/surface/schema"),C(FRONTIER))),
            G(prior,"/surface"),"authenticated-measured-scene-task-and-exact-dependency-scope"))),
        ("permissions",T(first,C(True),call("live",state,preset))),
        ("total",Len(G(root,"/solidReconstruction/components"))),
        ("complete",Both(Q("eq",first,C(False)),Either(Q("eq",Len(G(state,"/completed")),V("total")),
            Q("ne",G(state,"/provisional"),C(None))))),
        ("next",T(Either(first,V("complete")),state,call("record",state,V("request"),preset))),
        ("native",T(V("complete"),T(Q("eq",G(state,"/provisional"),C(None)),
            call("finish",state,V("request"),V("scope")),call("withhold",state,V("request"))),
            R(state=C("measured-depth-scene-in-progress"),objects=C([]),outputs=C([]),artifacts=C([]),
                completedRegions=Len(G(V("next"),"/completed")),totalRegions=V("total")))),
    ],R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),
        phase=T(V("complete"),C("measured-depth-scene-reopened"),T(first,C("retained-original-depth-plan"),C("retained-measured-region"))),
        nativeState=V("native"),
        continuation=T(V("complete"),C(None),R(schema=C(RESUME),scope=V("scope"),surface=V("next"))),
        retainedArtifacts=C([])))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(context,"/authenticated"),C(True)),Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(context,"/entry/namespace"),C(namespace)),Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),
        Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+field),I("/task/"+field)) for field in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authentic,stage,"live-host-authenticated-measured-scene-task")),functions)
