"""Owned, evidence-bound spectral response and repeated-capture noise fitting.

The portable program reads exact oriented original codes through the existing
resource scope, estimates response/noise from the declared fit captures, and
evaluates separate held-out captures. It never writes a calibrated asset back
to the executable or trains a receiver. The result is a reviewable candidate.
"""
from __future__ import annotations

from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Concat,Both,Either,Require,Range,Program
from .production_native import native_invocation,native_result,uuid_functions,resource_functions,scoped_request,bounded_image_projection


def calibration_program(namespace,plan,operations):
    p=plan["inverse_profile"]
    transport=plan["sensor_transport"]
    roots=plan["calibration_evidence"]
    functions={**uuid_functions(),**resource_functions()}
    entries={key:operations[name] for key,name in plan["entries"].items()}
    def define(name,parameters,body):
        functions["calibration."+name]={"parameters":parameters,"body":body}
    def call(name,*args):
        return Call("calibration."+name,*args)
    def every(items,predicate,name="item"):
        return Q("eq",Len(Filter(items,predicate,name)),Len(items))
    def total(items):
        return Fold(items,C(0.),A("add",V("acc"),V("item")))
    def distinct(items):
        return Q("eq",Len({"op":"unique","value":items}),Len(items))
    def solve(matrix,right):
        return {"op":"linear.solve","matrix":matrix,"right":right}
    def info(handle):
        return G({"op":"native.query","request":scoped_request(handle,operation=C("resourceInfo"),id=G(handle,"/object"))},"/info")

    handle=V("handle")
    define("resource",["handle"],R(handle=handle,info=info(handle)))
    declared=V("declared")
    selected=Filter(V("resources"),Q("eq",G(V("item"),"/info/sha256"),G(declared,"/sha256")))
    define("select",["resources","declared"],Require(Both(
        Q("in",G(declared,"/root"),C(list(roots))),
        Q("eq",At(C(roots),G(declared,"/root")),G(declared,"/sha256")),
        Q("eq",Len(selected),C(1))),
        G(At(selected,C(0)),"/handle"),"calibration-source-must-match-exact-authorized-evidence-digest"))
    code=V("code")
    define("linear",["code","encoding"],T(Q("eq",V("encoding"),C("linear")),code,
        T(Q("le",code,C(0.04045)),A("div",code,C(12.92)),
            A("pow",A("div",A("add",code,C(0.055)),C(1.055)),C(2.4)))))
    group=V("group")
    origin=G(group,"/origin")
    extent=G(group,"/extent")
    width=At(extent,C(0))
    height=At(extent,C(1))
    define("capture",["resources","declared","group"],L([
        ("handle",call("select",V("resources"),declared)),
        ("decoded",bounded_image_projection(V("handle"),plan,extent=extent,channels=4,
            maximum_pixels=plan["maximum_source_pixels"],exact_origin=origin)),
        ("metadata",R(sourceBitDepth=G(V("decoded"),"/native/sourceBitDepth"),
            srgbIntent=G(V("decoded"),"/native/srgbIntent"),
            otherColorMetadata=G(V("decoded"),"/native/otherColorMetadata"),iccProfileSha256=G(V("decoded"),"/native/iccProfileSha256",C(None)),pngColorSha256=G(V("decoded"),"/native/pngColorSha256",C(None)))),
        ("values",Require(Both(
            Q("eq",G(V("decoded"),"/sourceSha256"),G(declared,"/sha256")),
            Q("eq",G(V("decoded"),"/sourcePixels/sampleFormat"),C("uint16-expanded-rgba")),
            Q("eq",G(V("decoded"),"/sourcePixels/shape"),List(C(1),C(4),height,width)),
            Q("le",Z("add",At(origin,C(0)),width),G(V("decoded"),"/native/width")),
            Q("le",Z("add",At(origin,C(1)),height),G(V("decoded"),"/native/height")),
            Either(Both(Q("eq",G(V("metadata"),"/otherColorMetadata"),C(False)),Q("eq",G(V("metadata"),"/iccProfileSha256"),C(None)),Q("eq",G(V("metadata"),"/pngColorSha256"),C(None))),Both(
                Q("eq",V("metadata"),G(declared,"/sourceColorMetadata",C(None))),
                Q("in",G(declared,"/colorCalibrationEvidence",C(None)),C(list(roots)))))),
            G(V("decoded"),"/sourcePixels/values"),"exact-unresampled-calibration-capture"))],
        R(values=V("values"),source=V("handle"),metadata=V("metadata"),
          extent=List(G(V("decoded"),"/native/width"),G(V("decoded"),"/native/height")))))

    # The existing generic evaluator visits exact source arrays once. The
    # acquisition program owns the registration, partition and fit policy;
    # no spatial noise estimate or learned receiver proxy substitutes for it.
    channel=V("channel")
    count=V("count")
    policy=V("policy")
    low=G(policy,"/clippedLow")
    high=G(policy,"/clippedHigh")
    acc=V("acc")

    spectral=V("spectral")
    bands=Range(C(0),C(len(transport["wavelengthsNm"])))
    sensor=Map(C([0,1,2]),A("mul",G(group,"/exposure"),total(Map(bands,
        A("mul",At(G(group,"/referenceSpectrum"),V("item")),
            At(C(transport["quadratureWeightsNm"]),V("item")),
            At(At(G(spectral,"/sensorResponse"),V("item")),channel))))),"channel")
    define("observation",["resources","group","spectral","encoding","policy"],L([
        ("count",Require(Both(Q("eq",Len(origin),C(2)),Q("eq",Len(extent),C(2)),
            Q("ge",At(origin,C(0)),C(0)),Q("ge",At(origin,C(1)),C(0)),
            Q("gt",width,C(0)),Q("gt",height,C(0)),
            Q("le",Z("mul",width,height),C(p["maximumObservationPixels"])),
            Q("gt",G(group,"/exposure"),C(0.)),
            Q("eq",Len(G(group,"/referenceSpectrum")),C(len(transport["wavelengthsNm"]))),
            every(G(group,"/referenceSpectrum"),Q("ge",V("item"),C(0.))),
            Q("in",G(group,"/referenceEvidence"),C(list(roots))),
            Q("in",G(group,"/conditionEvidence"),C(list(roots))),
            Q("eq",G(group,"/referenceUnit"),C("radiance-per-nm")),
            Q("eq",Len(G(group,"/captures")),C(2))),
            Z("mul",width,height),"calibration-measured-spectrum-and-exact-window-required")),
        ("mask",G(group,"/mask",C(None))),
        ("mask",T(Q("eq",V("mask"),C(None)),Map(Range(C(0),count),C(True)),
            Require(Q("eq",Len(V("mask")),count),V("mask"),"calibration-mask-matches-window"))),
        ("left",call("capture",V("resources"),At(G(group,"/captures"),C(0)),group)),
        ("right",call("capture",V("resources"),At(G(group,"/captures"),C(1)),group)),
        ("matched",Require(Both(Q("eq",G(V("left"),"/extent"),G(V("right"),"/extent")),
            Q("eq",G(V("left"),"/metadata"),G(V("right"),"/metadata"))),C(True),"calibration-repeat-capture-geometry-or-color-mismatch")),
        ("statistics",{"op":"image.pairedStatistics","left":V("left"),"right":V("right"),"mask":V("mask"),"encoding":V("encoding"),"policy":policy})],
        R(x=Concat(C([1.]),sensor),means=Map(V("statistics"),G(V("item"),"/mean")),
          variances=Map(V("statistics"),G(V("item"),"/variance")),counts=Map(V("statistics"),G(V("item"),"/count")),
          partition=G(group,"/partition"),sourceWork=G(group,"/sourceWork"),
          sourceDigests=Map(G(group,"/captures"),G(V("item"),"/sha256")),
          sources=List(G(V("left"),"/source"),G(V("right"),"/source")),origin=origin,extent=extent,
          referenceEvidence=G(group,"/referenceEvidence"),conditionEvidence=G(group,"/conditionEvidence"))))

    # Solve weighted normal equations with a source-work-balanced weight.
    # A singular/ill-conditioned design must fail rather than fabricate a fit.
    rows=V("rows")
    row=V("row")
    weight=A("div",C(1.),Len(Filter(rows,Q("eq",G(V("item"),"/sourceWork"),G(row,"/sourceWork")))))
    def sumrows(expr):
        return total(Map(rows,A("mul",weight,expr),"row"))
    n=V("n")
    x=G(row,"/x")
    matrix=Map(Range(C(0),n),Map(Range(C(0),n),sumrows(A("mul",At(x,V("i")),At(x,V("j")))),"j"),"i")
    rhs=Map(Range(C(0),n),sumrows(A("mul",At(x,V("i")),G(row,"/y"))),"i")
    define("normal",["rows","n"],R(matrix=matrix,right=rhs))
    coefficients=V("coefficients")
    prediction=total(Map(Range(C(0),Len(coefficients)),A("mul",At(x,V("item")),At(coefficients,V("item")))))
    define("loss",["rows","coefficients"],A("div",sumrows(A("pow",A("sub",prediction,G(row,"/y")),C(2.))),sumrows(C(1.))))
    define("fit",["rows","n"],L([("normal",call("normal",rows,n))],
        solve(G(V("normal"),"/matrix"),G(V("normal"),"/right"))))
    # Nonnegative two-parameter noise regression: evaluate the unconstrained
    # optimum if feasible, both active-set boundaries, and the zero corner.
    m=G(V("normal"),"/matrix")
    b=G(V("normal"),"/right")
    slope=lambda i:A("max",C(0.),A("div",At(b,C(i)),At(At(m,C(i)),C(i))))
    candidates=Concat(T(every(V("free"),Q("ge",V("item"),C(0.))),List(V("free")),C([])),
        List(List(slope(0),C(0.)),List(C(0.),slope(1)),C([0.,0.])))
    candidate=V("candidate")
    define("noiseFit",["rows"],L([
        ("normal",call("normal",rows,C(2))),
        ("free",solve(m,b)),
        ("candidates",candidates),
        ("best",Fold(V("candidates"),R(coefficients=C([0.,0.]),loss=call("loss",rows,C([0.,0.]))),
            L([("loss",call("loss",rows,candidate))],
                T(Q("lt",V("loss"),G(acc,"/loss")),R(coefficients=candidate,loss=V("loss")),acc)),"candidate"))],
        G(V("best"),"/coefficients")))
    response=V("response")
    define("responseRows",["observations","channel"],Map(V("observations"),R(
        x=G(V("item"),"/x"),y=At(G(V("item"),"/means"),channel),sourceWork=G(V("item"),"/sourceWork"))))
    define("noiseRows",["observations","channel","response","policy"],Map(V("observations"),R(
        x=List(C(1.),A("max",C(0.),A("sub",At(G(V("item"),"/means"),channel),At(response,C(0))))),
        y=A("sub",At(G(V("item"),"/variances"),channel),G(policy,"/minimumVariance")),
        sourceWork=G(V("item"),"/sourceWork"))))
    define("fitChannel",["fit","held","channel","policy"],L([
        ("responseRows",call("responseRows",V("fit"),channel)),
        ("response",call("fit",V("responseRows"),C(4))),
        ("noiseRows",call("noiseRows",V("fit"),channel,response,policy)),
        ("noise",call("noiseFit",V("noiseRows"))),
        ("heldResponse",call("responseRows",V("held"),channel)),
        ("heldNoise",call("noiseRows",V("held"),channel,response,policy))],
        R(response=response,noise=V("noise"),fitResponseRms=A("sqrt",call("loss",V("responseRows"),response)),
          heldResponseRms=A("sqrt",call("loss",V("heldResponse"),response)),
          fitNoiseRms=A("sqrt",call("loss",V("noiseRows"),V("noise"))),
          heldNoiseRms=A("sqrt",call("loss",V("heldNoise"),V("noise"))))))

    document=V("document")
    groups=G(document,"/groups")
    fit=V("fit")
    held=V("held")
    fitworks=Map(fit,G(V("item"),"/sourceWork"))
    heldworks=Map(held,G(V("item"),"/sourceWork"))
    capture_roots=Fold(groups,C([]),Concat(acc,Map(G(V("item"),"/captures"),G(V("capture"),"/sha256"),"capture")))
    policy_check=Both(Q("gt",G(policy,"/minimumValidPixels"),C(0)),
        Q("gt",G(policy,"/minimumVariance"),C(0.)),Q("ge",low,C(0.)),Q("lt",low,high),Q("le",high,C(1.)),
        *[Q("gt",G(policy,"/"+key),C(0.)) for key in ("maximumFitResponseRms","maximumHeldResponseRms","maximumFitNoiseRms","maximumHeldNoiseRms")])
    measurements=Fold(groups,C(0),Z("add",acc,Z("mul",C(6),Z("mul",At(G(V("item"),"/extent"),C(0)),At(G(V("item"),"/extent"),C(1))))))
    result=V("result")
    admission=every(result,Both(*[Q("le",G(V("item"),"/"+key),G(policy,"/"+limit)) for key,limit in (
        ("fitResponseRms","maximumFitResponseRms"),("heldResponseRms","maximumHeldResponseRms"),
        ("fitNoiseRms","maximumFitNoiseRms"),("heldNoiseRms","maximumHeldNoiseRms"))]))
    evidence=Fold(groups,List(I("/calibrationRoot"),G(spectral,"/evidenceRoot")),Concat(acc,
        List(G(V("item"),"/referenceEvidence"),G(V("item"),"/conditionEvidence")),
        Map(G(V("item"),"/captures"),G(V("capture"),"/root"),"capture")))
    asset=R(schema=C("asterion.radiometric-calibration/1"),
        id=Call("identity",C(namespace),I("/seed"),R(operation=C(plan["operation"]),document=V("docInfo"),policy=policy)),
        evidence={"op":"unique","value":evidence},wavelengthsNm=C(transport["wavelengthsNm"]),
        quadratureWeightsNm=C(transport["quadratureWeightsNm"]),sensorResponse=G(spectral,"/sensorResponse"),encoding=V("encoding"),
        sensorToLinear=Map(result,List(*[At(G(V("item"),"/response"),C(i)) for i in (1,2,3)])),
        blackOffset=Map(result,At(G(V("item"),"/response"),C(0))),
        readNoiseVariance=Map(result,At(G(V("item"),"/noise"),C(0))),
        shotNoiseCoefficient=Map(result,At(G(V("item"),"/noise"),C(1))),
        minimumVariance=G(policy,"/minimumVariance"),clippedLow=low,clippedHigh=high)
    source_handles=G(I(""),"/nativeInputs/source")
    body=L([
        ("policy",Require(Q("ne",I("/calibrationFitPolicy"),C(None)),I("/calibrationFitPolicy"),"calibration-fit-policy-required")),
        ("policyCheck",Require(policy_check,C(True),"calibration-fit-policy-invalid")),
        ("docHandle",Require(Q("eq",Len(G(I(""),"/nativeInputs/calibration")),C(1)),At(G(I(""),"/nativeInputs/calibration"),C(0)),"one-measured-calibration-document")),
        ("docInfo",info(V("docHandle"))),
        ("docAdmission",Require(Both(Q("in",I("/calibrationRoot"),C(list(roots))),
            Q("eq",At(C(roots),I("/calibrationRoot")),G(V("docInfo"),"/sha256")),
            Q("le",G(V("docInfo"),"/size"),C(p["maximumCalibrationBytes"]))),C(True),"authorized-bounded-calibration-document")),
        ("raw",Call("read_resource",V("docHandle"))),
        ("decoded",G(native_invocation(namespace,entries["document_decode"],R(bytes=G(V("raw"),"/bytes"))),"/result")),
        ("document",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("docInfo"),"/sha256")),
            Q("eq",G(V("decoded"),"/value/schema"),C("asterion.sensor-calibration-observations/1"))),
            G(V("decoded"),"/value"),"actual-calibration-document-digest-and-schema")),
        ("encoding",Require(Q("in",G(document,"/encoding"),C(["linear","sRGB"])),G(document,"/encoding"),"calibration-declared-code-transfer")),
        ("spectral",G(document,"/spectralCalibration")),
        ("spectralAdmission",Require(Both(Q("in",G(spectral,"/evidenceRoot"),C(list(roots))),
            Q("eq",G(spectral,"/wavelengthsNm"),C(transport["wavelengthsNm"])),
            Q("eq",G(spectral,"/quadratureWeightsNm"),C(transport["quadratureWeightsNm"])),
            Q("eq",Len(G(spectral,"/sensorResponse")),C(len(transport["wavelengthsNm"]))),
            every(G(spectral,"/sensorResponse"),Both(Q("eq",Len(V("band")),C(3)),
                every(V("band"),Q("ge",V("item"),C(0.)))),"band")),C(True),"independently-measured-spectral-response")),
        ("groupsCheck",Require(Both(Q("ge",Len(groups),C(8)),Q("le",Len(groups),C(p["maximumViews"])),
            every(groups,Q("in",G(V("item"),"/partition"),C(["fit","held-out"]))),
            distinct(capture_roots),Q("le",measurements,C(p["maximumMeasurements"]))),C(True),"bounded-disjoint-calibration-capture-selection")),
        ("resources",Map(Require(Q("eq",Len(source_handles),Z("mul",C(2),Len(groups))),source_handles,"complete-repeat-capture-selection"),
            call("resource",V("item")))),
        ("observations",Map(groups,call("observation",V("resources"),V("item"),spectral,V("encoding"),policy))),
        ("fit",Filter(V("observations"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("held",Filter(V("observations"),Q("eq",G(V("item"),"/partition"),C("held-out")))),
        ("partitionCheck",Require(Both(Q("ge",Len({"op":"unique","value":fitworks}),C(4)),
            Q("ge",Len({"op":"unique","value":heldworks}),C(4)),
            Q("eq",Len(Filter(heldworks,Q("in",V("item"),fitworks))),C(0))),C(True),"source-work-disjoint-fit-and-held-out-calibration")),
        ("result",Map(C([0,1,2]),call("fitChannel",fit,held,channel,policy),"channel")),
        ("candidate",R(schema=C("asterion.sensor-calibration-candidate/1"),calibration=asset,metrics=result,conditionalResidualChecksPassed=admission,
            observations=V("observations"),document=R(source=V("docHandle"),sha256=G(V("docInfo"),"/sha256")),
            fitPolicy=policy,canonicalWrite=C(False),independentAcceptance=C("pending"),
            requiresTransportRevision=Q("ne",G(spectral,"/sensorResponse"),C(transport["sensorResponse"])))),
        ("output",G(native_invocation(namespace,entries["export"],R(media=V("candidate"))),"/result"))],
        native_result("E02",namespace,plan,payload=R(conditionalResidualChecksPassed=admission,canonicalWrite=C(False),
            independentAcceptance=C("pending")),construction=V("candidate"),encoded=V("output"),format_="json",medium="owned:sensor-calibration-candidate"))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
