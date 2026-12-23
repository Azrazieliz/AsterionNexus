"""Bounded full-sensor E02 transport, including an independently fitted scene.

Each tile traces the original complete camera with global pixel identities.
Only its actual radiometric moments remain live; completed f64 radiance,
variance and sample counts become independently readable lossless resources.
The inverse fit is performed once against its disjoint original observations.
"""
from __future__ import annotations

from .contracts import OwnedFault
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Concat,Both,Either,Require,Range,Program
from .production_native import native_invocation,native_result,scoped_request
from .visual_tiling_native import tiling_policy,_request


def tiled_physical_task(namespace,plan,entries,functions,prepared,request,*,inverse=False):
    p=tiling_policy(plan["high_resolution"],plan["extent"],1)
    if not {"transport_tiled","tile_retain64","tiles_export","radiometry_export"}<=entries.keys() or not plan.get("checkpoint_input"):
        raise OwnedFault("incomplete_plan","Full sensor transport requires its actual bounded moments, float64 retention and complete streamed export")
    functions=dict(functions)
    call=lambda name,*args:Call("raster."+name,*args)
    define=lambda name,args,body:functions.update({"raster."+name:{"parameters":args,"body":body}})
    invoke=lambda name,inputs:G(native_invocation(namespace,entries[name],inputs),"/result")
    height,width=plan["extent"];pixels=height*width;overlap=p["overlapPixels"];sx,sy=width-overlap,height-overlap
    maximum=lambda a,b:T(Q("gt",a,b),a,b)
    ceildiv=lambda n,d:Z("div",Z("add",n,Z("sub",d,C(1))),d)
    state=V("state");context=V("taskContext");captured=I("/request");prior=G(context,"/continuation")
    first=Q("eq",G(context,"/checkpoint/stage"),C(0))
    scope={"op":"digest","domain":"owned-authenticated-full-sensor-transport/v1","value":R(entry=G(context,"/entry"),request=request,
        context=G(context,"/context"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),policy=C(p),numericPolicy=G(context,"/numericPolicy"))}
    define("prepare",[],prepared)
    initialize=L([("request",request),("width",G(V("request"),"/width")),("height",G(V("request"),"/height")),
        ("extent",Require(Both(Q("gt",V("width"),C(0)),Q("gt",V("height"),C(0)),Q("le",Z("mul",V("width"),V("height")),C(p["maximumPixels"]))),C(True),"complete-physical-image-pixel-grant")),
        ("columns",ceildiv(maximum(C(1),Z("sub",V("width"),C(overlap))),C(sx))),
        ("rows",ceildiv(maximum(C(1),Z("sub",V("height"),C(overlap))),C(sy))),
        ("count",Require(Q("le",Z("mul",V("columns"),V("rows")),C(p["maximumTiles"])),Z("mul",V("columns"),V("rows")),"complete-physical-image-retained-tile-grant")),
        ("prepared",call("prepare"))],R(schema=C("asterion.tiled-radiometry-state/1"),phase=C("fit" if inverse else "render"),
            width=V("width"),height=V("height"),columns=V("columns"),rows=V("rows"),count=V("count"),index=C(0),prepared=V("prepared"),
            physical=C(None) if inverse else G(V("prepared"),"/physical"),seed=G(V("prepared"),"/seed" if inverse else "/seedBytes"),
            fit=C(None),checkpoint=C(None),tiles=C([]),artifacts=C([]),paused=C(False)))
    define("initialize",[],initialize)
    if inverse:
        fit=L([("fit",Call("inverse.fit",G(state,"/prepared"),G(state,"/fit/state",C(None))))],Merge(state,R(fit=V("fit"),
            phase=T(G(V("fit"),"/complete"),C("render"),C("fit")),physical=T(G(V("fit"),"/complete"),L([
                ("selected",At(G(V("fit"),"/result/alternatives"),G(V("fit"),"/result/selected")))],
                R(scene=G(V("selected"),"/native/scene"),camera=T(Q("eq",G(request,"/outputCamera",C(None)),C(None)),At(G(V("selected"),"/native/cameras"),C(0)),G(request,"/outputCamera")),
                    unobserved=G(V("selected"),"/native/unobserved"),fitAlternative=G(V("fit"),"/result/selected"))),C(None)))))
        define("fit",["state"],fit)
    sample=Call("inverse.sensor",V("rendered"),V("element")) if inverse else Call("radiance.display",At(G(V("rendered"),"/radiance/values"),V("element")),G(request,"/exposure"),G(request,"/toneMapping"))
    display=R(shape=C([1,3,height,width]),values=Map(Range(C(0),C(3*pixels)),A("sub",A("mul",C(2.),A("min",C(1.),A("max",C(0.),sample))),C(1.)),"element"))
    artifact=lambda identity,encoded,filename:R(id=identity,bytes=G(encoded,"/bytes"),mime=G(encoded,"/mime"),sha256=G(encoded,"/sha256"),filename=C(filename),construction=V("scope"))
    retained=L([("display",display),
        ("image",invoke("tile_retain64",R(media=R(pixels=V("display"),origin=List(V("x"),V("y")))))),
        ("radiometry",invoke("radiometry_export",R(media=R(schema=C("asterion.radiometric-tile/1"),origin=List(V("x"),V("y")),extent=C([width,height]),
            fullExtent=List(G(state,"/width"),G(state,"/height")),radiance=G(V("rendered"),"/radiance"),varianceOfMean=G(V("rendered"),"/varianceOfMean"),
            sampleCounts=G(V("rendered"),"/sampleCounts"),clock=G(V("rendered"),"/clock"),transport=G(V("rendered"),"/transport"),
            sensor=C(plan.get("radiometric_calibration")),numericPrecision=C("float64-radiance-and-variance; exact-integer-sample-counts"))))),
        ("imageId",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),tile=G(state,"/index"),role=C("physical-display-tile")))),
        ("rawId",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),tile=G(state,"/index"),role=C("actual-radiometric-statistics")))),
        ("imageArtifact",artifact(V("imageId"),V("image"),"Asterion-physical-image-tile.astile")),
        ("rawArtifact",artifact(V("rawId"),V("radiometry"),"Asterion-radiometric-tile.json")),
        ("tile",R(id=V("imageId"),sha256=G(V("image"),"/sha256"),radiometry=V("rawId"),radiometrySha256=G(V("radiometry"),"/sha256"),
            origin=List(V("x"),V("y")),extent=C([width,height]),sensorWindow=G(V("rendered"),"/clock/sensorWindow")))],
        Merge(state,R(index=Z("add",G(state,"/index"),C(1)),checkpoint=C(None),paused=C(False),
            tiles=Concat(G(state,"/tiles"),List(V("tile"))),artifacts=Concat(G(state,"/artifacts"),List(V("imageArtifact"),V("rawArtifact"))))))
    render=L([("x",Z("mul",Z("rem",G(state,"/index"),G(state,"/columns")),C(sx))),
        ("y",Z("mul",Z("div",G(state,"/index"),G(state,"/columns")),C(sy))),
        ("rendered",invoke("transport_tiled",R(scene=G(state,"/physical/scene"),camera=G(state,"/physical/camera"),extent=C([width,height]),seed=G(state,"/seed"),
            rasterWindow=R(origin=List(V("x"),V("y")),fullExtent=List(G(state,"/width"),G(state,"/height"))),**{plan["checkpoint_input"]:G(state,"/checkpoint")})))],
        T(G(V("rendered"),"/transport/complete"),retained,Merge(state,R(checkpoint=G(V("rendered"),"/checkpoint"),paused=G(V("rendered"),"/transport/samplingComplete")))))
    define("render",["state","scope"],render)
    handles=G(context,"/artifacts/artifacts")
    blocks=Map(G(state,"/tiles"),L([
        ("artifacts",Filter(G(state,"/artifacts"),Q("eq",G(V("item"),"/id"),G(V("tile"),"/id")))),
        ("artifact",At(Require(Q("eq",Len(V("artifacts")),C(1)),V("artifacts"),"actual-physical-display-tile-identity"),C(0))),
        ("matches",Filter(handles,Both(Q("eq",G(V("item"),"/name"),G(V("artifact"),"/taskArtifactName")),
            Q("eq",G(V("item"),"/sha256"),G(V("tile"),"/sha256")),Q("eq",G(V("item"),"/bytes"),G(V("artifact"),"/size")))))],
        R(retained=At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"journal-authenticated-exact-physical-tile"),C(0)))),"tile")
    evidence=R(inverse=G(state,"/fit/result"),calibration=C(plan.get("radiometric_calibration")),
        sources=Map(G(state,"/prepared/observations"),R(source=G(V("item"),"/source"),sha256=G(V("item"),"/sourceSha256"),partition=G(V("item"),"/partition"),
            camera=G(V("item"),"/camera"),exposure=G(V("item"),"/exposure"),
            observedSource=G(V("item"),"/sourceMetadata",C(None)))),sourceCalibration=G(state,"/prepared/calibrationDocument")) if inverse else R(
        reference=R(source=G(state,"/prepared/reference/source"),sha256=G(state,"/prepared/reference/sourceSha256"),
            observedSource=G(state,"/prepared/reference/observedSource",C(None))))
    construction=R(physical=G(state,"/physical"),evidence=evidence,nativeConstruction=G(state,"/prepared/nativeConstruction"),knowledgeCooperation=G(state,"/prepared/knowledgeCooperation",C(None)),tiles=G(state,"/tiles"),
        fullExtent=List(G(state,"/width"),G(state,"/height")),tileExtent=C([width,height]),overlap=C(overlap),
        display=R(exposure=G(request,"/exposure"),toneMapping=G(request,"/toneMapping"),encoding=C("sRGB"),conventionalRangeClipping=C(True)),
        nativeRadiometry=C("lossless independently readable float64 mean/variance and exact sample counts per tile"),
        globalSampling=C("original-camera-rays-and-original-global-pixel-production-and-pilot-identities"),
        exportVerification=G(V("png"),"/metadata"),independentPhysicalAcceptance=C("pending"))
    authority=C([])
    if inverse:
        authority=Map(G(request,"/authorityChecks",C([])),L([("reply",{"op":"native.invoke","request":scoped_request(G(V("check"),"/source"),operation=G(V("check"),"/source/operation"),
            inputs=R(native=G(At(G(state,"/fit/result/alternatives"),G(state,"/fit/result/selected")),"/native"),construction=construction,protectedFeatures=G(request,"/protectedPaths",C([]))))})],
            R(source=G(V("check"),"/source"),reply=V("reply"),accepted=Q("eq",At(G(V("reply"),"/result"),G(V("check"),"/acceptedRole")),C(True)))),"check")
    final=native_result("E02",namespace,plan,payload=R(width=G(state,"/width"),height=G(state,"/height"),physicalReconstruction=C(inverse),complete=C(True),nativeRadiometricTiles=G(state,"/tiles")),
        construction=Merge(construction,R(authorityInvocations=V("authority"))),encoded=V("png"),format_="png",medium="media:image")
    finish=L([("blocks",blocks),("png",invoke("tiles_export",R(media=R(schema=C("asterion.image-tiles/1"),extent=List(G(state,"/width"),G(state,"/height")),
        tileExtent=C([width,height]),overlap=C(overlap),tiles=V("blocks"))))),
        ("authority",authority),("admitted",Require(Q("eq",Len(Filter(V("authority"),G(V("item"),"/accepted"))),Len(V("authority"))),C(True),"source-physical-authority-rejected-complete-image")),
        ("result",_request(final,request))],Merge(V("result"),R(artifacts=Concat(G(V("result"),"/artifacts"),G(state,"/artifacts")))))
    next_=T(Q("eq",G(state,"/phase"),C("fit")),call("fit",state),call("render",state,V("scope"))) if inverse else call("render",state,V("scope"))
    stage=L([("scope",scope),
        ("state",T(first,call("initialize"),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.tiled-radiometry-continuation/1")),Q("eq",G(prior,"/scope"),V("scope")),
            Q("eq",G(prior,"/image/schema"),C("asterion.tiled-radiometry-state/1"))),G(prior,"/image"),"authenticated-full-sensor-transport-scope"))),
        ("complete",Both({"op":"not","value":first},Q("eq",G(state,"/phase"),C("render")),Q("eq",G(state,"/index"),G(state,"/count")))),
        ("next",T(Either(first,V("complete")),state,next_)),
        ("result",T(V("complete"),finish,R(state=C("incomplete-physical-image"),artifacts=G(V("next"),"/artifacts"),objects=C([]),outputs=C([]),
            completedTiles=G(V("next"),"/index"),totalTiles=G(V("next"),"/count"),phase=G(V("next"),"/phase"),requiresNewTransportPolicy=G(V("next"),"/paused"))))],
        R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),T(G(V("next"),"/paused"),C("paused"),C("yielded"))),
            phase=T(V("complete"),C("complete-full-sensor-image"),G(V("next"),"/phase")),nativeState=V("result"),
            continuation=T(V("complete"),C(None),R(schema=C("asterion.tiled-radiometry-continuation/1"),scope=V("scope"),image=V("next"))),retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),Q("eq",G(context,"/entry/namespace"),C(namespace)),
        Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+field),I("/task/"+field)) for field in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],Require(authentic,stage,"live-host-authenticated-full-sensor-task")),functions)
