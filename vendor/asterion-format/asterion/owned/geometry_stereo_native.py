"""Phone-native calibrated color stereo within the ordinary editable E03 file."""
from __future__ import annotations

from copy import deepcopy
import math

from ..knowledge_providers import At,Both,C,Call,Concat,Filter,Fold,G,I,L,Len,List,Map,Merge,Program,Q,R,Require,T,V,Z
from .contracts import OwnedFault
from .geometry_surface_native import surface_policy
from .production_native import native_invocation,native_result,resource_functions,scoped_request,uuid_functions


def stereo_enrollment(value, max_source_bytes, surface):
    integer=("maximumOriginalBytes","maximumRasterPixelsPerView","maximumVertices","maximumTriangles",
             "inverseDepthSamples","patchRadiusPixels","sampleSpacingPixels","minimumAlpha",
             "maximumIndependentDepthPixels","minimumIndependentSamples")
    scalar=("minimumTextureVariance","minimumCorrelation","minimumDistinctCorrelationMargin","maximumReciprocalPixels",
            "maximumReciprocalMetres","maximumSurfaceEdgeMetres","maximumNeighbourDepthRatio","minimumBaselineMetres",
            "maximumIndependentErrorSigma","minimumIndependentCoverage")
    mandatory=set(integer)|set(scalar)
    if (not isinstance(value,dict) or set(value)!={"policy","collections"} or not isinstance(value["policy"],dict)
            or not mandatory<=set(value["policy"])<=mandatory|{"slantedPatch","multiView","verifyTriangularSourceInterior","surveyedCamera","stereoTransfer","depthTransfer","stereoRelativePose","originalSurfaceRegions","measuredLensRectification"}
            or not isinstance(value["collections"],dict) or not value["collections"]):
        raise OwnedFault("invalid_stereo_enrollment","Actual stereo reconstruction requires signed collection handles and whole-work bounds")
    p=value["policy"]
    if (any(type(p[k]) is not int or p[k]<=0 for k in integer)
            or any(type(p[k]) not in (int,float) or not math.isfinite(p[k]) or p[k]<=0 for k in scalar)
            or p["maximumOriginalBytes"]>max_source_bytes or p["maximumVertices"]>surface["vertices"]
            or p["maximumTriangles"]>surface["faces"] or p["minimumAlpha"]>255
            or p["inverseDepthSamples"]<5 or p["inverseDepthSamples"]>65536 or p["patchRadiusPixels"]>64
            or p["minimumCorrelation"]>1 or p["minimumDistinctCorrelationMargin"]>=1
            or p["minimumIndependentCoverage"]>1 or p["maximumNeighbourDepthRatio"]<=1):
        raise OwnedFault("invalid_stereo_enrollment","Calibrated stereo numeric or resource policy leaves the owning E03 spatial profile")
    if "verifyTriangularSourceInterior" in p and type(p["verifyTriangularSourceInterior"]) is not bool:
        raise OwnedFault("invalid_stereo_enrollment","Triangle interior verification must bind an explicit actual original-observation choice")
    if "slantedPatch" in p:
        opt=p["slantedPatch"]
        if (not isinstance(opt,dict) or set(opt)!={"slopeSamplesPerAxis","maximumRelativeInverseDepthSlope","refinementLevels"}
                or type(opt["slopeSamplesPerAxis"]) is not int or opt["slopeSamplesPerAxis"] not in (3,5,7)
                or type(opt["refinementLevels"]) is not int or not 0<=opt["refinementLevels"]<=5
                or type(opt["maximumRelativeInverseDepthSlope"]) not in (int,float)
                or not 0<opt["maximumRelativeInverseDepthSlope"]<.5):
            raise OwnedFault("invalid_stereo_enrollment","Actual bounded slanted-patch search requires usable inverse-depth slope and refinement limits")
    if "multiView" in p:
        opt=p["multiView"]
        if (not isinstance(opt,dict) or set(opt)!={"maximumSupportViews","minimumCoherentSources","maximumViewAgreementMetres"}
                or type(opt["maximumSupportViews"]) is not int or type(opt["minimumCoherentSources"]) is not int
                or not 2<=opt["minimumCoherentSources"]<=opt["maximumSupportViews"]<=8
                or type(opt["maximumViewAgreementMetres"]) not in (int,float)
                or not 0<opt["maximumViewAgreementMetres"]<=p["maximumSurfaceEdgeMetres"]):
            raise OwnedFault("invalid_stereo_enrollment","Multi-view reconstruction requires resolved metric agreement among independently calibrated original views")
    if "surveyedCamera" in p:
        cp=p["surveyedCamera"]
        whole={"maximumAnchors","minimumFitAnchors","minimumHeldoutAnchors","iterations","eigenSweeps"}
        scalar={"maximumFitRmsSigma","maximumHeldoutRmsSigma","minimumDepth","huberSigma","eigenTolerance","rankTolerance"}
        if (not isinstance(cp,dict) or set(cp)!=whole|scalar
                or any(type(cp[k]) is not int or cp[k]<=0 for k in whole)
                or any(type(cp[k]) not in (int,float) or not math.isfinite(cp[k]) or cp[k]<=0 for k in scalar)
                or cp["minimumFitAnchors"]<6 or cp["minimumHeldoutAnchors"]<2
                or cp["minimumFitAnchors"]+cp["minimumHeldoutAnchors"]>cp["maximumAnchors"]
                or cp["iterations"]>16 or cp["eigenSweeps"]>256
                or cp["eigenTolerance"]>=1 or cp["rankTolerance"]>=1):
            raise OwnedFault("invalid_stereo_enrollment","Surveyed cameras need disjoint fitting and independent metric anchors under bounded projective estimation")
    if "stereoTransfer" in p:
        opt=p["stereoTransfer"]
        if ("multiView" not in p or "surveyedCamera" not in p or not isinstance(opt,dict)
                or not {"maximumSeedReprojectionPixels","minimumTriangulationSine"}<=set(opt)<={"maximumSeedReprojectionPixels","minimumTriangulationSine","automaticOriginalFeatures"}
                or any(type(opt[k]) not in (int,float) or not math.isfinite(opt[k]) for k in ("maximumSeedReprojectionPixels","minimumTriangulationSine"))
                or not 0<opt["maximumSeedReprojectionPixels"]<=p["maximumReciprocalPixels"]
                or not 0<opt["minimumTriangulationSine"]<1):
            raise OwnedFault("invalid_stereo_enrollment","Transfer needs two metric references, a separately checked camera fit, and finite reciprocal geometry bounds")
        if "automaticOriginalFeatures" in opt:
            f=opt["automaticOriginalFeatures"]
            integral={"tilePixels":(5,128),"patchSampleStride":(1,4),"maximumFeaturesPerImage":(12,1024)}
            floats={"minimumPatchCorrelation","minimumDistinctMatchMargin"}
            if (not isinstance(f,dict) or set(f)!=set(integral)|floats|{"targetSigmaPixels"}
                    or any(type(f[k]) is not int or not a<=f[k]<=z for k,(a,z) in integral.items())
                    or any(type(f[k]) not in (int,float) or not math.isfinite(f[k]) for k in floats)
                    or not .7<=f["minimumPatchCorrelation"]<=1 or not 0<f["minimumDistinctMatchMargin"]<1
                    or not isinstance(f["targetSigmaPixels"],list) or len(f["targetSigmaPixels"])!=2
                    or any(type(v) not in (int,float) or not math.isfinite(v) or v<.5 for v in f["targetSigmaPixels"])):
                raise OwnedFault("invalid_stereo_enrollment","Automatic support images need signed pixel matching bounds and conservative target uncertainty")
    if "depthTransfer" in p:
        opt=p["depthTransfer"]
        if ("surveyedCamera" not in p or not isinstance(opt,dict)
                or set(opt)!={"maximumRegisteredDepthPixels","maximumAnchorDepthSigmaMetres"}
                or type(opt["maximumRegisteredDepthPixels"]) is not int
                or not 1<=opt["maximumRegisteredDepthPixels"]<=p["maximumRasterPixelsPerView"]
                or type(opt["maximumAnchorDepthSigmaMetres"]) not in (int,float)
                or not math.isfinite(opt["maximumAnchorDepthSigmaMetres"])
                or opt["maximumAnchorDepthSigmaMetres"]<=0):
            raise OwnedFault("invalid_stereo_enrollment","Original depth transfer needs nonzero measured uncertainty and full registered raster bounds")
    if "stereoRelativePose" in p:
        opt=p["stereoRelativePose"]
        counts={"maximumAnchorCount","eigenSweeps"}
        numbers={"eigenTolerance","minimumRelativeRank","maximumEssentialDefect","minimumTriangulationSine",
                 "maximumBaselineMetres","maximumReprojectionPixels","maximumTriangulationGapMetres"}
        if (not isinstance(opt,dict) or not counts|numbers<=set(opt)<=counts|numbers|{"automaticOriginalFeatures","jointPoseRefinement"}
                or any(type(opt[k]) is not int or opt[k]<=0 for k in counts)
                or any(type(opt[k]) not in (int,float) or not math.isfinite(opt[k]) or opt[k]<=0 for k in numbers)
                or opt["maximumAnchorCount"]<12 or opt["eigenSweeps"]>256
                or any(opt[k]>=1 for k in ("eigenTolerance","minimumRelativeRank","minimumTriangulationSine"))
                or opt["maximumEssentialDefect"]>=.5
                or opt["maximumBaselineMetres"]<p["minimumBaselineMetres"]
                or opt["maximumReprojectionPixels"]>p["maximumReciprocalPixels"]
                or opt["maximumTriangulationGapMetres"]>p["maximumReciprocalMetres"]):
            raise OwnedFault("invalid_stereo_enrollment","Original relative pose needs independent metric scale and bounded disjoint correspondence fit")
        if "jointPoseRefinement" in opt:
            r=opt["jointPoseRefinement"]
            numeric={"differenceStep":(1e-8,1e-3),"huberPixels":(0,p["maximumReciprocalPixels"]),
                     "maximumPoseStepRadians":(.001,.25),"damping":(0,1)}
            if (not isinstance(r,dict) or set(r)!=set(numeric)|{"maximumIterations"}
                    or type(r["maximumIterations"]) is not int or not 1<=r["maximumIterations"]<=24
                    or any(type(r[k]) not in (int,float) or not math.isfinite(r[k]) or not a<=r[k]<=z
                           for k,(a,z) in numeric.items())
                    or r["huberPixels"]<=0 or r["damping"]<=0):
                raise OwnedFault("invalid_stereo_enrollment","Joint pose needs bounded robust source-only refinement preserving the measured scale")
        if "automaticOriginalFeatures" in opt:
            f=opt["automaticOriginalFeatures"]
            integral={"tilePixels":(5,128),"patchSampleStride":(1,4),"maximumFeaturesPerImage":(12,1024),
                      "maximumConsensusTrials":(1,64)}
            floats={"minimumPatchCorrelation","minimumDistinctMatchMargin","minimumConsensusFraction"}
            if (not isinstance(f,dict) or set(f)!=set(integral)|floats
                    or any(type(f[k]) is not int or not a<=f[k]<=z for k,(a,z) in integral.items())
                    or any(type(f[k]) not in (int,float) or not math.isfinite(f[k]) for k in floats)
                    or not .7<=f["minimumPatchCorrelation"]<=1 or not 0<f["minimumDistinctMatchMargin"]<1
                    or not .6<=f["minimumConsensusFraction"]<=1):
                raise OwnedFault("invalid_stereo_enrollment","Automatic stereo matching needs bounded original pixel feature grants")
    if "originalSurfaceRegions" in p:
        rules=p["originalSurfaceRegions"]
        if (p.get("verifyTriangularSourceInterior") is not True or not isinstance(rules,dict)
                or set(rules)!={"maximumRegions","maximumVerticesPerPolygon","minimumInteriorPixels"}
                or type(rules["maximumRegions"]) is not int or not 1<=rules["maximumRegions"]<=256
                or type(rules["maximumVerticesPerPolygon"]) is not int or not 3<=rules["maximumVerticesPerPolygon"]<=128
                or type(rules["minimumInteriorPixels"]) not in (int,float) or not math.isfinite(rules["minimumInteriorPixels"])
                or rules["minimumInteriorPixels"]<p["maximumReciprocalPixels"]):
            raise OwnedFault("invalid_stereo_enrollment","Original semantic regions need bounded interior-checked two-view face correspondence")
    if "measuredLensRectification" in p:
        rules=p["measuredLensRectification"]
        numeric={"maximumWithheldResidualPixels","minimumMappingDifferentialMargin","maximumNormalizedRadius","minimumValidRasterFraction"}
        if (not isinstance(rules,dict) or set(rules)!=numeric|{"minimumWithheldLandmarks","maximumWithheldLandmarks"}
                or any(type(rules[k]) not in (int,float) or not math.isfinite(rules[k]) or rules[k]<=0 for k in numeric)
                or any(type(rules[k]) is not int for k in ("minimumWithheldLandmarks","maximumWithheldLandmarks"))
                or not 4<=rules["minimumWithheldLandmarks"]<=rules["maximumWithheldLandmarks"]<=512
                or rules["minimumMappingDifferentialMargin"]>=1 or rules["minimumValidRasterFraction"]>1):
            raise OwnedFault("invalid_stereo_enrollment","Measured lens profiles require independent original validation and admitted visible coverage")
    for identity,handle in value["collections"].items():
        if (not isinstance(identity,str) or not identity or not isinstance(handle,dict)
                or set(handle)!={"namespace","revision","object"} or any(not isinstance(n,str) or not n for n in handle.values())
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            raise OwnedFault("invalid_stereo_enrollment","Expected an exact independently signed calibrated stereo collection object")
    return deepcopy(value)


def stereo_program(namespace, plan, operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    collections=plan["stereo"]["collections"]
    f={**uuid_functions(),**resource_functions(with_preflight=True)}
    preparation=C(surface_policy(plan["surface_preparation"]))
    policy=plan["stereo"]["policy"]
    settings=V("setting")
    scope=V("scope")
    heldout=G(scope,"/independentDepth",C(None))
    read=V("read")
    def invoke(ident, **inputs):
        return G(native_invocation(namespace,entries[ident],R(**inputs)),"/result")
    def read_row(handle, pointer):
        return {"op":"native.query","request":scoped_request(handle,operation=C("get"),kind=C("objects"),
            id=G(handle,"/object"),pointer=C(pointer),limit=C(1))}
    def archived(source_id):
        return R(namespace=G(source_id,"/namespace"),revision=G(source_id,"/revision"),object=G(source_id,"/object"))
    h=V("handle")
    maximum=C(policy["maximumOriginalBytes"])
    f["stereo.original-info"]={"parameters":["handle","expected","mime"],"body":
        L([("exact",Require(Both(Q("ne",G(h,"/revision"),C("self")),Q("eq",Len(V("expected")),C(64))),
                C(True),"actual exact original stereo resource and digest")),
            ("reply",{"op":"native.query","request":scoped_request(h,operation=C("resourceInfo"),id=G(h,"/object"))}),
            ("info",G(V("reply"),"/info"))],
            Require(Both(Q("eq",G(V("reply"),"/namespace"),G(h,"/namespace")),
                Q("eq",G(V("reply"),"/revision"),G(h,"/revision")),
                Q("eq",G(V("info"),"/sha256"),V("expected")),Q("in",G(V("info"),"/mime"),V("mime")),
                Q("gt",G(V("info"),"/size"),C(0)),Q("le",G(V("info"),"/size"),maximum)),
                V("reply"),"authorized bounded exact stereo original metadata"))}
    f["stereo.read-original"]={"parameters":["handle","expected","mime"],"body":
        L([("reply",Call("stereo.original-info",h,V("expected"),V("mime"))),
            ("read",Call("read_bounded_preflight_original",h,maximum,V("reply")))],
            Require(Q("eq",G(read,"/resourcePin/sha256"),V("expected")),read,"actual calibrated stereo immutable original"))}
    def resource(name, digest, mime):
        return Call("stereo.read-original",G(scope,"/"+name),digest,C(mime))
    fitted=G(V("fitting"),"/measured")
    requirement=V("requirements")
    prepared_asset=V("preparedAsset")
    prepared_component=At(G(prepared_asset,"/components"),C(0))
    labels=G(prepared_component,"/faceLabels")
    regions_observed=Q("ne",G(prepared_component,"/reconstructionEvidence/semanticAttachments",C(None)),C(None))
    fitting_originals=Concat(List(archived(G(scope,"/left")),archived(G(scope,"/right"))),
        Map(G(scope,"/supportViews",C([])),archived(G(V("item"),"/original"))))
    fitting_digests=Concat(G(scope,"/schemaData/sourceSha256"),Map(G(scope,"/supportViews",C([])),G(V("item"),"/sha256")))
    seed_pin=G(scope,"/registrationDepth",C(None))
    observed_holdout=L([
        ("distinct",Require(Both(T(Q("in",archived(heldout),fitting_originals),C(False),C(True)),
            T(Q("in",G(scope,"/independentDepthSha256"),fitting_digests),C(False),C(True)),
            T(Q("eq",seed_pin,C(None)),C(True),Both(Q("ne",archived(heldout),archived(seed_pin)),
                Q("ne",G(scope,"/independentDepthSha256"),G(scope,"/registrationDepthSha256"))))),
            C(True),"held-out depth must not duplicate any fitting original by pin or byte digest")),
        ("pin",resource("independentDepth",G(scope,"/independentDepthSha256"),["application/json"])),
        ("depth",invoke("depth_decode",bytes=G(V("pin"),"/bytes"))),
    ],R(depth=Require(Both(Q("eq",G(V("depth"),"/sourceSha256"),G(scope,"/independentDepthSha256")),
        Q("ne",G(V("depth"),"/value/independentPartition/sourceWork"),G(scope,"/sourceWork")),
        Q("gt",Len(G(V("depth"),"/value/independentPartition/sourceWork")),C(0)),
        Q("eq",G(V("depth"),"/value/independentPartition/schema"),C("asterion.depth-independent-partition/1")),
        Q("gt",Len(G(V("depth"),"/value/independentPartition/captureLineage")),C(0)),
        Q("eq",Len(Filter(G(V("depth"),"/value/independentPartition/captureLineage"),
            Q("in",V("item"),G(scope,"/captureLineage")))),C(0))),
        G(V("depth"),"/value"),"held-out depth must be from an independent original work and acquisition lineage"),
        pin=G(V("pin"),"/resourcePin")))
    seed_depth=G(scope,"/registrationDepth",C(None))
    seed_sha=G(scope,"/registrationDepthSha256",C(None))
    registration=L([
        ("bound",Require(Both(Q("ne",seed_depth,C(None)),Q("eq",Len(seed_sha),C(64)),
            Q("ne",seed_sha,G(scope,"/independentDepthSha256",C(None)))),
            seed_sha,"registered fitting depth must not be used as held-out verification depth")),
        ("pin",resource("registrationDepth",V("bound"),["application/json"])),
        ("depth",invoke("depth_decode",bytes=G(V("pin"),"/bytes"))),
        ("evidence",Require(Both(Q("eq",G(V("depth"),"/sourceSha256"),seed_sha),
            Q("eq",G(V("depth"),"/value/registeredColorSha256"),At(G(scope,"/schemaData/sourceSha256"),C(0)))),
            G(V("depth"),"/value"),"registered metric camera anchor colors belong to the exact original fitting image")),
    ],R(data=R(value=V("evidence"),originalSha256=seed_sha),pin=G(V("pin"),"/resourcePin")))
    captured=Q("ne",G(fitted,"/displayAppearance",C(None)),C(None))
    asset=Merge(R(frame=G(fitted,"/frame"),lengthUnit=C("m"),components=G(fitted,"/components"),
        joints=C([]),materials=T(captured,C([{"id":"stereo-original-srgb-display","base_color":[1.,1.,1.,1.],
            "unlit":True,"metallic":0.,"roughness":1.}]),C([{"id":"stereo-uncalibrated-surface","base_color":[.5,.5,.5,1.],
            "metallic":0.,"roughness":1.}])),surfaceConstruction=requirement),
        R(extras=R(appearanceProvenance=T(captured,C("sampled original sRGB appearance, not relightable reflectance"),
            C("UVs are actual original reference coordinates; diagnostic material is not recovered reflectance")))))
    source_hashes=G(scope,"/schemaData/sourceSha256")
    view=V("view")
    support=G(scope,"/supportViews",C([]))
    cap=policy.get("multiView",{"maximumSupportViews":1,"minimumCoherentSources":1})
    image_mimes=C(["image/png","image/jpeg","image/webp"])
    def info(handle,digest):
        return Call("stereo.original-info",handle,digest,image_mimes)
    def materialize(handle,reply):
        return Call("read_bounded_preflight_original",handle,maximum,reply)
    support_info=L([
        ("view_pin",G(view,"/original")),
        ("lineage",Require(Both(Q("gt",Len(G(view,"/captureLineage")),C(0)),
            Q("eq",Len(Filter(G(view,"/captureLineage"),Q("in",V("item"),G(scope,"/captureLineage")))),Len(G(view,"/captureLineage")))),
            C(True),"each calibrated support view must share the signed collection's declared original lineage scope")),
    ],R(view=view,reply=info(V("view_pin"),G(view,"/sha256"))))
    support_read=L([("view",G(V("admittedView"),"/view")),
        ("actual",materialize(G(view,"/original"),G(V("admittedView"),"/reply"))),
    ],R(bytes=G(V("actual"),"/bytes"),sha256=G(view,"/sha256"),original=G(V("actual"),"/resourcePin"),
        projection=G(view,"/projection",C(None)),surveyedCamera=G(view,"/surveyedCamera",C(None)),transferCamera=G(view,"/transferCamera",C(None)),
        measuredLens=G(view,"/measuredLens",C(None)),projectionRaster=G(view,"/projectionRaster",C(None)),extent=G(view,"/extent"),depthRangeMetres=G(view,"/depthRangeMetres")))

    fitting=L([
        ("support",Require(Both(Q("le",Len(support),C(cap["maximumSupportViews"]-1)),
            Q("ge",Len(support),C(cap["minimumCoherentSources"]-1))),support,"actual bounded signed calibrated support-view census")),
        ("left_info",info(G(scope,"/left"),At(source_hashes,C(0)))),
        ("right_info",info(G(scope,"/right"),At(source_hashes,C(1)))),
        ("support_info",Map(V("support"),support_info,"view")),
        ("total_bytes",Fold(V("support_info"),Z("add",G(V("left_info"),"/info/size"),G(V("right_info"),"/info/size")),
            Z("add",V("acc"),G(V("item"),"/reply/info/size")))),
        ("aggregate",Require(Q("le",V("total_bytes"),C(plan["maximum_original_bytes_total"])),C(True),
            "combined exact color originals exceed the authorized E03 codec input budget")),
        ("left",materialize(G(scope,"/left"),V("left_info"))),
        ("right",materialize(G(scope,"/right"),V("right_info"))),
        ("support_reads",Map(V("support_info"),support_read,"admittedView")),
        ("registration",T(Q("eq",G(scope,"/schemaData/rightDepthTransfer",C(None)),C(None)),
            R(data=C(None),pin=C(None)),registration)),
        ("measured",invoke("stereo_fit",bytes=G(V("left"),"/bytes"),rightBytes=G(V("right"),"/bytes"),
            calibration=G(scope,"/schemaData"),heldout=C(None),registrationDepth=G(V("registration"),"/data"),
            supportViews=Map(V("support_reads"),R(bytes=G(V("item"),"/bytes"),sha256=G(V("item"),"/sha256"),
                projection=G(V("item"),"/projection"),surveyedCamera=G(V("item"),"/surveyedCamera"),transferCamera=G(V("item"),"/transferCamera"),
                measuredLens=G(V("item"),"/measuredLens"),projectionRaster=G(V("item"),"/projectionRaster"),extent=G(V("item"),"/extent"),depthRangeMetres=G(V("item"),"/depthRangeMetres"))))),
        ("binding",Require(Both(Q("eq",G(V("measured"),"/sourceSha256"),source_hashes),
            Q("eq",G(V("measured"),"/supportSourceSha256"),Map(V("support_reads"),G(V("item"),"/sha256")))),
            C(True),"fitted geometry came from the exact selected original pair and support roster")),
    ],R(measured=V("measured"),pins=R(
        left=G(V("left"),"/resourcePin"),right=G(V("right"),"/resourcePin"),
        registrationDepth=G(V("registration"),"/pin"),support=Map(V("support_reads"),G(V("item"),"/original")),
        fittingColorBytes=V("total_bytes"))))

    body=L([
        ("setting",At(C(collections),Require(Q("in",I("/capture"),C(list(collections))),I("/capture"),
            "selected calibrated stereo collection belongs to this E03 file"))),
        ("signed",read_row(settings,"/payload/calibratedStereo")),
        ("row",At(Require(Both(G(V("signed"),"/complete"),Q("eq",Len(G(V("signed"),"/records")),C(1)),
            Q("eq",G(V("signed"),"/namespace"),G(settings,"/namespace")),Q("eq",G(V("signed"),"/revision"),G(settings,"/revision"))),
            G(V("signed"),"/records"),"actual independently signed stereo calibration object"),C(0))),
        ("scope",Require(Both(Q("eq",G(V("row"),"/id"),G(settings,"/object")),G(V("row"),"/present"),
            Q("eq",G(V("row"),"/value/schema"),C("asterion.calibrated-stereo-collection/1")),
            Q("gt",Len(G(V("row"),"/value/sourceWork")),C(0)),Q("gt",Len(G(V("row"),"/value/captureLineage")),C(0)),
            Q("ne",archived(G(V("row"),"/value/left")),archived(G(V("row"),"/value/right")))),
            G(V("row"),"/value"),"stereo originals, calibration, and source lineage belong to the same signed collection")),
        ("fitting",fitting),
        ("requirements",R(components=Map(G(fitted,"/components"),R(component=G(V("item"),"/id"),
            protectedVertices=C([]),featureEdges=C([]))))),
        ("initial",asset),
        ("prepared",{"op":"geometry.prepare-retained-surface","asset":V("initial"),"policy":preparation}),
        ("preparedAsset",Require(Q("eq",G(V("prepared"),"/state"),C("prepared")),G(V("prepared"),"/asset"),
            "actual editable stereo mesh must survive ordinary surface preparation")),
        ("asset",T(regions_observed,Merge(prepared_asset,R(extras=Merge(G(prepared_asset,"/extras",C({})),
            R(asterionStereoObservedRegions=R(schema=C("asterion.stereo-observed-face-labels/1"),
                component=G(prepared_component,"/id"),faceLabels=labels,sourceSha256=source_hashes,
                taxonomyAuthority=C(False)))))),prepared_asset)),
        ("requirements",G(V("prepared"),"/requirements")),
        ("encoded",invoke("export",media=V("asset"))),
        ("decoded",invoke("export_decode",bytes=G(V("encoded"),"/bytes"))),
        ("binding",Require(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("encoded"),"/sha256")),
            C(True),"independent decoder must observe the exact emitted stereo GLB")),
        ("proof",{"op":"geometry.verify-export","asset":V("asset"),"decoded":V("decoded"),"requirements":requirement,
            "policy":preparation,"openDepthEvidence":C(None),"closedDepthEvidence":C(None),"trimPlane":C(None)}),
        ("observed",Require(Q("eq",G(V("proof"),"/state"),C("verified-structure")),V("proof"),
            "real editable stereo geometry and mesh UVs must reopen conventionally")),
        # Request the exact evaluation original only after preparation,
        # conventional encoding and independent structural verification.
        ("evaluation",L([
            ("holdout",T(Q("eq",heldout,C(None)),R(depth=C(None),pin=C(None)),observed_holdout)),
            ("readback",invoke("stereo_reopen",decoded=V("decoded"),authored=V("asset"),heldout=G(V("holdout"),"/depth"))),
            ("observed",Require(Both(G(V("readback"),"/usedActualActiveScene"),
                Q("eq",G(V("readback"),"/reopenedGlbSha256"),G(V("encoded"),"/sha256"))),
                V("readback"),"original presentation and independent depth must survive conventional reopening when present"))
        ],R(observed=V("observed"),pin=G(V("holdout"),"/pin")))),
        ("heldoutReopen",G(V("evaluation"),"/observed")),
        ("pins",Merge(G(V("fitting"),"/pins"),R(calibration=archived(settings),heldout=G(V("evaluation"),"/pin"),
            captureLineage=G(scope,"/captureLineage")))),
    ],native_result("E03",namespace,plan,payload=Merge(V("asset"),R(nativeStateRetained=C(True),
            reconstructionStatus=C("calibrated-stereo-visible-surface"),independentGeometryVerification=C("pending-qualification"))),
        construction=R(asset=V("asset"),surfaceSourceAsset=V("initial"),surfaceProducer=C(plan["operation"]),
            surfacePreparation=V("prepared"),surfaceRequirements=requirement,exportVerification=V("observed"),
            rigRequirements=C({"components":[],"jointAnchors":[],"poses":[]}),stereoEvidence=V("pins"),cameraCalibration=G(fitted,"/cameraCalibration"),
            independentlyMeasuredDepth=G(V("heldoutReopen"),"/nativeDepthObservation"),independentReopenedDepth=V("heldoutReopen"),
            directOriginalDepthConstruction=C(False),learnedProposalUsed=C(False),
            depthSources=C([]),epistemic=C("derived from calibrated color; unknown regions remain open"),
            empiricalAcceptance=C("pending")),
        encoded=V("encoded"),format_="glb",medium="media:mesh",acquisition_state=C("calibrated_stereo_candidate")))
    return Program(body,f)
