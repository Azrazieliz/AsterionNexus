"""E03-owned solid source selection and screened-Poisson construction.

Depth records are actual original resources, decoded through the native JSON
codec and pinned by their computed byte digests. A record contains its actual
depth/mask/error/free-space arrays and calibrated projection; source assertions
remain distinct from independent acceptance. The acquired native-structure
mechanism chooses applicable components and scopes before numerical execution.
"""
from __future__ import annotations
from copy import deepcopy
import math
from .contracts import OwnedFault
from .resolver_native import const,var,record,get,at,bind,call,compare,branch,map_,require,function
from .production_native import native_invocation,length,integer,arithmetic
from .construction_native import range_,flat


def directional_gloss_policy(spec, reconstruction):
    integer_keys = {"maximumRetainedAngularSamples", "maximumFitIntervals",
        "minimumDepthMatchedPixelsPerView", "minimumFitIlluminationViews"}
    real_keys = {"maximumRadianceResidualSigma", "maximumCompatibleRoughnessWidth",
        "fitIntervalResolution", "minimumFitHalfAngleCosineSpan", "minimumInteriorBarycentricWeight",
        "minimumHeldoutLightDirectionCosineDeficit"}
    def positive(number):
        try:
            return type(number) in (int,float) and math.isfinite(number) and number > 0
        except OverflowError:
            return False
    if (not isinstance(spec,dict) or set(spec)-{"fitDielectricIor","maximumMeasuredRoughnessCharts"}!={"schema",*integer_keys,*real_keys}
            or spec["schema"]!="asterion.e03-ordinary-dielectric-gloss-acquisition/1"
            or reconstruction.get("maximumHeldoutReflectanceResidualSigma") is None
            or reconstruction.get("maximumClosedHeldoutFirstHitSigma") is None):
        raise OwnedFault("invalid_resource_profile","Directional material acquisition needs exact original independent depth and independently fitted diffuse")
    if (any(type(spec[key]) is not int or spec[key]<=0 for key in integer_keys)
            or any(not positive(spec[key]) for key in real_keys)):
        raise OwnedFault("invalid_resource_profile","Choose explicit bounded angular capture counts and finite positive optical tolerances")
    minimum_views=spec["minimumFitIlluminationViews"]
    if (minimum_views<2 or minimum_views+3>reconstruction["maximumSources"]
            or spec["maximumFitIntervals"]<2
            or spec["minimumDepthMatchedPixelsPerView"]*(minimum_views+1)>spec["maximumRetainedAngularSamples"]
            or spec["maximumRadianceResidualSigma"]>10 or spec["maximumCompatibleRoughnessWidth"]>.5
            or not 2**-28<=spec["fitIntervalResolution"]<=spec["maximumCompatibleRoughnessWidth"]*.25
            or spec["minimumFitHalfAngleCosineSpan"]>=1 or spec["minimumInteriorBarycentricWeight"]>=1/3
            or spec["minimumHeldoutLightDirectionCosineDeficit"]>=1):
        raise OwnedFault("invalid_resource_profile","Directional material proof needs independent lamp conditions, retained samples and coherent interval precision")
    if "maximumMeasuredRoughnessCharts" in spec:
        charts=spec["maximumMeasuredRoughnessCharts"]
        if (type(charts) is not int or charts<2 or charts>reconstruction["maximumFaces"]
                or "originalUvTexture" not in reconstruction or "fitDielectricIor" in spec):
            raise OwnedFault("invalid_resource_profile","Spatial roughness needs bounded independent charts with measured UV/diffuse authority and a common known Fresnel index")
    if "fitDielectricIor" in spec:
        ior=spec["fitDielectricIor"]
        if (not isinstance(ior,dict) or set(ior)!={"minimum","maximum","maximumCompatibleWidth"}
                or not all(positive(value) for value in ior.values()) or ior["minimum"]<1
                or ior["maximum"]>3.4028234663852886e38 or not 0<ior["maximumCompatibleWidth"]<ior["maximum"]-ior["minimum"]):
            raise OwnedFault("invalid_resource_profile","Choose a finite dielectric-index domain with a narrower independently observable interval")
    return deepcopy(spec)


def original_uv_texture_policy(spec,reconstruction):
    counts={"width","height","maximumChartTexelPairs","minimumFitViewsPerTexel","minimumSupportedTexels","minimumHeldoutMatchedPixelsPerView"}
    limits={"minimumQualifiedAtlasCoverage","maximumHeldoutAbsoluteLinearRgbError"}
    def bounded(value):
        try:
            return type(value) in (int,float) and math.isfinite(value) and 0<value<=1
        except OverflowError:
            return False
    if (not isinstance(spec,dict) or set(spec)!={"schema",*counts,*limits}
            or spec["schema"]!="asterion.e03-original-rgbd-uv-atlas-fit/1"
            or reconstruction.get("maximumClosedHeldoutFirstHitSigma") is None
            or any(type(spec[name]) is not int or spec[name]<=0 for name in counts)
            or any(not bounded(spec[name]) for name in limits)):
        raise OwnedFault("invalid_resource_profile","The fitted UV texture needs explicit bounded texel, coverage and held-out original evidence policy")
    if (spec["width"]>2**32-1 or spec["height"]>2**32-1 or spec["minimumSupportedTexels"]>spec["width"]*spec["height"]
            or not 2<=spec["minimumFitViewsPerTexel"]<reconstruction["maximumSources"]):
        raise OwnedFault("invalid_resource_profile","Measured UV texture needs actual atlas size and separate fitted and held-out original captures")
    return deepcopy(spec)


def poisson_policy(value):
    counts=("maximumSources","maximumDepthPixels","maximumSamples","maximumComponents","maximumCells","maximumNodes",
        "maximumTetrahedra","maximumNonzeros","maximumStencil","maximumVertices","maximumFaces","maximumPairChecks",
        "maximumSupportLeaves","maximumFreeCells","maximumDepth","maximumBalancePasses","maximumIterations","maximumLevels",
        "smoothingSweeps","coarseSweeps","maximumLabelBytes","holdoutStride","minimumFittingSamples")
    zero_counts=("minimumDepth","minimumHeldoutSamples")
    reals=("isovalue","screeningWeight","normalSupportScale","resolutionSigmaScale","normalFieldScale","relativeResidualTolerance",
        "absoluteResidualTolerance","maximumFitPotentialRms","maximumHeldoutPotentialRms","minimumConfidence","minimumFacingCosine",
        "maximumRelativeDepthJump","minimumPositiveDepth","minimumDoubleArea","cameraRankTolerance","barycentricTolerance",
        "freeSpaceSigmaMargin","maximumNormalizedSigma","minimumIsovalueSeparation","minimumComponentVolume")
    if not isinstance(value,dict) or set(value)-{"openTextureRegistrations","requireExplicitDepthPartition","maximumClosedHeldoutFirstHitSigma","maximumHeldoutReflectanceResidualSigma","directionalGloss","originalUvTexture"}!=set(counts+zero_counts+reals):
        raise OwnedFault("invalid_resource_profile","Solid reconstruction requires the complete actual adaptive, solver, evidence and extraction bounds")
    if any(type(value[k]) is not int or value[k]<=0 for k in counts) or any(type(value[k]) is not int or value[k]<0 for k in zero_counts):
        raise OwnedFault("invalid_resource_profile","Actual screened-Poisson counts must be explicit bounded integers")
    if any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<=0 for k in reals):
        raise OwnedFault("invalid_resource_profile","Actual screened-Poisson tolerances must be finite and positive")
    if value["maximumDepth"]>20 or value["minimumDepth"]>value["maximumDepth"] or value["holdoutStride"]<2 or value["isovalue"]>=1 or value["minimumIsovalueSeparation"]>=value["isovalue"]:
        raise OwnedFault("invalid_resource_profile","Adaptive solid resolution, source partition and chosen isovalue must be coherent")
    if value["minimumConfidence"]>1 or value["minimumFacingCosine"]>1 or value["relativeResidualTolerance"]>=1 or value["cameraRankTolerance"]>=1 or value["barycentricTolerance"]>=.01:
        raise OwnedFault("invalid_resource_profile","Actual observation and numerical acceptance domains")
    if "requireExplicitDepthPartition" in value and type(value["requireExplicitDepthPartition"]) is not bool:
        raise OwnedFault("invalid_resource_profile","Choose explicit boolean authority for original independent depth partitions")
    if "maximumClosedHeldoutFirstHitSigma" in value:
        sigma=value["maximumClosedHeldoutFirstHitSigma"]
        if (type(sigma) not in (int,float) or not math.isfinite(sigma) or sigma<=0
                or not value.get("requireExplicitDepthPartition") or value["minimumHeldoutSamples"]==0):
            raise OwnedFault("invalid_resource_profile","Closed first-hit verification requires a positive uncertainty bound and an explicit, nonempty original held-out partition")
    if "maximumHeldoutReflectanceResidualSigma" in value:
        maximum=value["maximumHeldoutReflectanceResidualSigma"]
        if (type(maximum) not in (int,float) or not math.isfinite(maximum) or maximum<=0
                or value.get("maximumClosedHeldoutFirstHitSigma") is None):
            raise OwnedFault("invalid_resource_profile","Calibrated material fitting requires a signed held-out radiance uncertainty limit and exact original first hits")
    if "directionalGloss" in value:
        directional_gloss_policy(value["directionalGloss"],value)
    if "originalUvTexture" in value:
        original_uv_texture_policy(value["originalUvTexture"],value)
    if "openTextureRegistrations" in value:
        registrations=value["openTextureRegistrations"]
        if not isinstance(registrations,dict) or len(registrations)>value["maximumComponents"]:
            raise OwnedFault("invalid_resource_profile","Original registered open textures require bounded actual component scope")
        for component,spec in registrations.items():
            if (not isinstance(component,str) or not 0<len(component)<=value["maximumLabelBytes"] or
                not isinstance(spec,dict) or spec.get("schema")!="asterion.native-depth-aligned-rgba/1" or
                spec.get("component")!=component or type(spec.get("materialIndex")) is not int or spec["materialIndex"]<0 or
                spec.get("coordinateConvention")!="top-left-source-texel-centres" or any(
                    not isinstance(spec.get(key),str) or len(spec[key])!=64 or any(byte not in "0123456789abcdef" for byte in spec[key])
                    for key in ("depthSourceSha256","textureRgbaSha256"))):
                raise OwnedFault("invalid_resource_profile","Pin the actual original depth camera and its registered RGBA bytes")
    return deepcopy(value)


def solid_schema(base,policy):
    from .resolver import object_schema  # Policy-only native selection must not import torch.
    p=poisson_policy(policy)
    label={"type":"string","minLength":1,"maxLength":p["maximumLabelBytes"]}
    count={"type":"integer","minimum":0,"maxDigits":20}
    scalar={"type":"number","maxDigits":24}
    positive={**scalar,"exclusiveMinimum":0}
    array=lambda item,maximum,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":maximum}
    shared={"component":label,"surfaceRole":label,
        "depthSources":array({**count,"maximum":p["maximumSources"]-1},p["maximumSources"],1),
        "domain":object_schema({"origin":array(scalar,3,3),"size":positive}),"targetEdgeLength":positive,
        "connectedComponents":{**count,"minimum":1},"genusSum":{"oneOf":[{"type":"null"},count]}}
    closed=object_schema({**shared,"targetCellSize":positive})
    if p.get("maximumClosedHeldoutFirstHitSigma") is not None:
        # Candidate counts have no semantic ceiling: native work and memory
        # grants, request limits, and physical support bound the search.
        closed["properties"]["hiddenCompletions"]=object_schema({
            "schema":{"const":"asterion.hidden-solid-completions/1"},
            "centreMetres":array(scalar,3,3),"wallDirection":array(scalar,3,3),
            "fullOffsetRadiusMetres":positive,"fixedRimRadiusMetres":positive,
            "offsetsMetres":{"type":"array","items":scalar,"minItems":2},
            "selectionDepthSources":array({**count,"maximum":p["maximumSources"]-1},p["maximumSources"])})
        closed["properties"]["hiddenCompletions"]["properties"]["designAssumption"]=object_schema({
            "offsetMetres":scalar,"reason":label})
    open_patch=object_schema({**shared,"mode":{"const":"open-depth-patch"},"boundaryLoops":{**count,"minimum":1},
        "topologySource":{**count,"maximum":p["maximumSources"]-1},"maximumPatchEdgeMetres":positive,"maximumHeldoutRayErrorSigma":positive})
    open_patch["properties"]["allowTriangularObservedCells"]={"type":"boolean"}
    open_patch["properties"]["oneSidedMeasuredNormals"]=object_schema({"minimumTangentSignalSigma":positive})
    open_patch["properties"]["fitViewFusion"]=object_schema({
        "maximumReprojectionPixels":positive,"maximumDisagreementSigma":positive,
        "minimumAdditionalFittingViews":{**count,"minimum":1}})
    open_patch["properties"]["fitViewFusion"]["properties"]["sharedCalibrationSigmaMetres"]={**scalar,"minimum":0}
    out=deepcopy(base)
    out["properties"]["solidReconstruction"]={"oneOf":[{"type":"null"},object_schema({"components":array({"oneOf":[closed,open_patch]},p["maximumComponents"],1)})]}
    out["required"]=sorted([*out["required"],"solidReconstruction"])
    return out


def poisson_functions(namespace,plan,entries):
    if not {"depth_decode","depth_fields"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Solid evidence requires its actual original-resource decoder")
    p=poisson_policy(plan["solid_reconstruction"])
    read=function(["handles"],bind([
        ("bounded",require(compare("le",length(var("handles")),const(p["maximumSources"])),const(True),"actual-depth-source-count-bound")),
    ],map_(var("handles"),"handle",bind([
        ("raw",call("read_bounded_animation_original",var("handle"),
            const(plan.get("maximum_original_geometry_bytes",plan.get("max_input_bytes",16<<20))))),
        ("decoded",get(native_invocation(namespace,entries["depth_decode"],record(bytes=get(var("raw"),"/bytes"))),"/result")),
        ("bound",require(compare("eq",get(var("decoded"),"/sourceSha256"),get(var("raw"),"/resourcePin/sha256")),
            get(var("raw"),"/resourcePin"),"actual-decoded-depth-must-match-the-signed-original-resource")),
    ],record(handle=var("handle"),resourcePin=var("bound"),sha256=get(var("decoded"),"/sourceSha256"),value=get(var("decoded"),"/value"))))))
    count,width=plan["depth_context_count"],plan["context_width"]
    positions=[[(math.sin if channel%2==0 else math.cos)(view*math.exp(-math.log(10000.)*(channel//2*2)/width))
        for channel in range(width)] for view in range(p["maximumSources"])]
    active=bind([
        ("context",get(native_invocation(namespace,entries["depth_fields"],record(media=get(var("row"),"/pixels"))),"/result/outputs/context")),
    ],record(values=map_(range_(const(count*width)),"element",arithmetic("add",at(get(var("context"),"/values"),var("element")),
        at(at(const(positions),var("index")),integer("rem",var("element"),const(width))))),mask=const([1.]*count)))
    absent=const({"values":[0.]*(count*width),"mask":[0.]*count})
    encoded=function(["features"],bind([
        ("rows",map_(range_(const(p["maximumSources"])),"index",bind([("row",at(get(var("features"),"/views"),var("index")))],
            branch(get(var("row"),"/active"),active,absent)))),
    ],record(values=flat(map_(var("rows"),"row",get(var("row"),"/values"))),mask=flat(map_(var("rows"),"row",get(var("row"),"/mask"))))))
    from .geometry_depth_frame_native import metric_frame_functions
    from .production_native import scoped_request
    from ..knowledge_providers import At, Both, C, Call, Entries, Filter, G, L, Len, Map, Merge, Q, R, Require, T, V
    native=metric_frame_functions()
    source=V("source")
    pin=V("auxiliaryPin")
    registration=V("registration")
    key=G(source,"/sha256")
    enrolled=Q("in",key,V("registered"))
    max_bytes=plan.get("maximum_original_geometry_bytes",plan.get("max_input_bytes",16<<20))
    native["solid.world-registration-original"]={"parameters":["auxiliaryPin","registration","root"],"body":L([
        ("info",G({"op":"native.query","request":scoped_request(pin,operation=const("resourceInfo"),
            id=get(pin,"/object"))},"/info")),
        ("admitted",Require(Both(Q("eq",G(V("info"),"/size"),G(pin,"/encodedBytes")),
            Q("le",G(pin,"/encodedBytes"),C(max_bytes)),Q("eq",G(V("info"),"/sha256"),G(pin,"/sha256"))),
            C(True),"actual-enrolled-world-calibration-resource-before-byte-read")),
        ("raw",Call("read_bounded_animation_original",pin,G(pin,"/encodedBytes"))),
        ("decoded",G(native_invocation(namespace,entries["depth_decode"],R(bytes=G(V("raw"),"/bytes"))),"/result")),
        ("bound",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(pin,"/sha256")),
            Q("eq",G(V("raw"),"/resourcePin/sha256"),G(pin,"/sha256")),
            Q("eq",G(V("decoded"),"/value/frame"),G(registration,"/targetFrame")),
            Q("eq",G(V("decoded"),"/value/independentPartition/role"),G(pin,"/role")),
            Q("eq",G(V("decoded"),"/value/registrationScope"),R(
                schema=C("asterion.registered-scene-depth-frame-scope/1"),
                registeredSubject=G(registration,"/registeredSubject"),component=G(registration,"/component"),
                targetFrame=G(registration,"/targetFrame")))),
            G(V("decoded"),"/value"),"same-scene-subject-component-and-actual-original-calibration-role")),
    ],R(handle=Merge(pin,R(evidenceRoot=V("root"))),resourcePin=G(V("raw"),"/resourcePin"),
        sha256=G(V("decoded"),"/sourceSha256"),value=V("bound")))}
    actual=G(registration,"/schema")
    automatic=T(Q("eq",actual,C("asterion.depth-rigid-original-feature-registration/1")),
        Merge(registration,R(automaticWorldOriginals=Map(Entries(G(registration,"/worldDepthOriginals")),
            Call("solid.world-registration-original",At(V("entry"),C(1)),registration,At(V("entry"),C(0))),"entry"))),
        Call("metric.frame-register",registration,R(frame=G(registration,"/targetFrame"),
            component=G(registration,"/component"),registeredSubject=G(registration,"/registeredSubject"))))
    native["solid.register-direct-depth-frames"]={"parameters":["sources","registry"],"body":L([
        ("registered",Map(Entries(V("registry")),At(V("item"),C(0)))),
        ("matched",Filter(V("sources"),enrolled,"source")),
        ("actual",Require(Q("eq",Len({"op":"unique","value":Map(V("matched"),key,"source")}),Len(V("registered"))),
            C(True),"all-signed-depth-registration-originals-are-present")),
    ],Map(V("sources"),T(enrolled,L([("registration",At(V("registry"),key))],
        Merge(source,R(frameRegistration=automatic))),source),"source"))}
    native.update({"solid.depth-sources":read,"solid.encode-depth":encoded})
    return native


def depth_slot(maximum_bytes):
    return {"id":"depth","label":"Original calibrated depth or RGB-D captures","acceptedMimeTypes":["application/json"],
        "extensions":[".json"],"required":False,"multiple":True,"maxBytes":maximum_bytes,"nativeRoles":["depth"]}


def _validate_measured_bearing(raw, rows, policy, authorized):
    """Signed original bearing pixels; no authored positions/seams/rig."""
    def fail():
        raise OwnedFault("unscoped_original_depth_bearing","Select the exact independent measured rest and alternate bearing captures")
    def label(value):
        return isinstance(value,str) and 1<=len(value)<=policy["maximumLabelBytes"]
    def sha(value):
        return isinstance(value,str) and len(value)==64 and all(ch in "0123456789abcdef" for ch in value)
    def positive(value):
        return type(value) in (float,int) and math.isfinite(value) and value>0
    def pixel(value):
        return isinstance(value,list) and len(value)==2 and all(type(n) is int and 0<=n<policy["maximumDepthPixels"] for n in value)
    metric_bounds={"maximumWorldDepthSigmaMetres","maximumRingResidualMetres","maximumAxisNormalSine","maximumAxisLineResidualMetres",
        "minimumFitRingSeparationMetres","minimumClearanceMetres","maximumPosePointResidualMetres","minimumObservedAngleRadians",
        "maximumReopenedPivotDistanceMetres","maximumReopenedAxisSine"}
    required={"schema","outerComponent","innerComponent","joint","registeredSubject","registeredRestPoseSha256","orientationGauge",
        "maximumMarkerSamples","rings","alternatePose"}|metric_bounds
    if (not isinstance(raw,dict) or set(raw)!=required or raw["schema"]!="asterion.depth-measured-bearing/1"
            or any(not label(raw[k]) for k in ("registeredSubject","outerComponent","innerComponent","joint"))
            or not sha(raw["registeredRestPoseSha256"]) or not all(positive(raw[k]) for k in metric_bounds)
            or raw["outerComponent"]==raw["innerComponent"] or raw["joint"]=="bearing-world-fixed"
            or {raw["outerComponent"],raw["innerComponent"]}!={row["component"] for row in rows}
            or any(row.get("mode") is not None for row in rows)
            or not raw["maximumWorldDepthSigmaMetres"]<min(raw["maximumRingResidualMetres"],raw["maximumPosePointResidualMetres"])
            or max(raw["maximumAxisNormalSine"],raw["maximumReopenedAxisSine"])>=1
            or raw["minimumObservedAngleRadians"]>=math.pi
            or type(raw["maximumMarkerSamples"]) is not int or not 15<=raw["maximumMarkerSamples"]<=16384):
        fail()
    gauge=raw["orientationGauge"]
    if (not isinstance(gauge,list) or len(gauge)!=3 or any(type(v) not in (int,float) or not math.isfinite(v) for v in gauge)
            or not any(gauge)):
        fail()
    slots={row["component"]:set(row["depthSources"]) for row in rows}
    rings=raw["rings"]
    if not isinstance(rings,list) or not 4<=len(rings)<=16:
        fail()
    fitted=0;checked=set();total=0
    for ring in rings:
        if (not isinstance(ring,dict) or set(ring)!={"source","sha256","component","role","pixels"}
                or not isinstance(ring["component"],str) or ring["component"] not in slots or type(ring["source"]) is not int
                or ring["source"] not in slots[ring["component"]] or not sha(ring["sha256"])
                or ring["role"] not in ("fit","heldout") or not isinstance(ring["pixels"],list)
                or len(ring["pixels"])<3 or len(ring["pixels"])>raw["maximumMarkerSamples"] or any(not pixel(p) for p in ring["pixels"])):
            fail()
        total+=len(ring["pixels"])
        if ring["role"]=="fit":
            if ring["component"]!=raw["outerComponent"]:
                fail()
            fitted+=1
        else:
            checked.add(ring["component"])
    if fitted!=2 or len(checked)!=2:
        fail()
    alternate=raw["alternatePose"]
    if (not isinstance(alternate,dict) or set(alternate)!={"registeredPoseSha256","originals","markers"}
            or not sha(alternate["registeredPoseSha256"]) or alternate["registeredPoseSha256"]==raw["registeredRestPoseSha256"]
            or not isinstance(alternate["originals"],list) or not 2<=len(alternate["originals"])<=policy["maximumSources"]-len(set().union(*slots.values()))
            or not isinstance(alternate["markers"],list) or not 2<=len(alternate["markers"])<=64):
        fail()
    originals=alternate["originals"]
    identities=set();hashes=set()
    for link in originals:
        if (not isinstance(link,dict) or set(link)-{"lease","lease_epoch","generation","selector"}!=
                {"namespace","revision","object","sha256","evidenceRoot"} or not sha(link["sha256"]) or link["sha256"] in hashes
                or not isinstance(link["evidenceRoot"],str) or link["evidenceRoot"] not in authorized
                or any(not isinstance(link[k],str) or not link[k] for k in ("namespace","revision","object"))
                or link["revision"]=="self" or not link["object"].startswith(link["namespace"]+":")):
            fail()
        pin=tuple(link[i] for i in ("namespace","revision","object"))
        if pin in identities:
            fail()
        identities.add(pin);hashes.add(link["sha256"])
    fitted=0;used=set()
    for pair in alternate["markers"]:
        if not isinstance(pair,dict) or set(pair)!={"role","reference","observed"} or pair["role"] not in ("fit","heldout"):
            fail()
        fitted+=pair["role"]=="fit"
        for field in ("reference","observed"):
            selected=pair[field]
            if (not isinstance(selected,dict) or set(selected)!={"source","sha256","pixel"}
                    or type(selected["source"]) is not int or not sha(selected["sha256"]) or not pixel(selected["pixel"])):
                fail()
            if field=="reference" and selected["source"] not in slots[raw["innerComponent"]]:
                fail()
            if field=="observed":
                if not 0<=selected["source"]<len(originals) or selected["sha256"]!=originals[selected["source"]]["sha256"]:
                    fail()
                used.add(selected["source"])
    if fitted!=1 or len(used)!=len(originals) or total+2*len(alternate["markers"])>raw["maximumMarkerSamples"]:
        fail()


def direct_depth_presets(value, policy, authorized=()):
    """Own complete measured-depth requests behind a visual choice."""
    if value is None:
        return {}
    p=poisson_policy(policy)
    if (not isinstance(value,dict) or not value
            or not p.get("requireExplicitDepthPartition") or not p["minimumHeldoutSamples"]
            or p.get("maximumClosedHeldoutFirstHitSigma") is None):
        raise OwnedFault("invalid_resource_profile","Direct depth presets require independent original capture and emitted first-hit verification")
    def label(v):
        return isinstance(v,str) and 0<len(v)<=p["maximumLabelBytes"]
    for key,preset in value.items():
        if not label(key) or key in {"auto","selected-depth"} or not isinstance(preset,dict) or set(preset)!={"scope","solidReconstruction"}:
            raise OwnedFault("invalid_resource_profile","Choose distinct labelled direct depth presets")
        scope=preset["scope"]
        request=preset["solidReconstruction"]
        if (not isinstance(scope,dict) or not {"schema","frame"}<=scope.keys()
                or set(scope)-{"schema","frame","diagnosticLinearRgb","frameRegistrations","measuredBearing"}
                or scope["schema"]!="asterion.direct-original-depth-construction/1" or not label(scope["frame"])):
            raise OwnedFault("invalid_resource_profile","A direct depth preset must name its registered metric frame")
        color=scope.get("diagnosticLinearRgb",[.5,.5,.5])
        if not isinstance(color,list) or len(color)!=3 or any(type(v) not in (int,float) or not 0<=v<=1 for v in color):
            raise OwnedFault("invalid_resource_profile","A neutral diagnostic material needs finite normalized linear RGB")
        rows=request.get("components") if isinstance(request,dict) and set(request)=={"components"} else None
        if not isinstance(rows,list) or not 0<len(rows)<=p["maximumComponents"]:
            raise OwnedFault("invalid_resource_profile","A direct depth preset needs bounded component requests")
        seen=set()
        for row in rows:
            if not isinstance(row,dict) or not label(row.get("component")) or not label(row.get("surfaceRole")) or row["component"] in seen:
                raise OwnedFault("invalid_resource_profile","Name exact distinct locally reconstructed components and their roles")
            seen.add(row["component"])
            sources=row.get("depthSources")
            if (not isinstance(sources,list) or not 2<=len(sources)<=p["maximumSources"]
                    or any(type(v) is not int or not 0<=v<p["maximumSources"] for v in sources) or len(set(sources))!=len(sources)):
                raise OwnedFault("invalid_resource_profile","Select distinct enrolled original capture slots")
            finite=lambda n:type(n) in (int,float) and math.isfinite(n)
            positive=lambda n:finite(n) and n>0
            domain=row.get("domain")
            components=row.get("connectedComponents")
            genus=row.get("genusSum")
            if (not isinstance(domain,dict) or set(domain)!={"origin","size"}
                    or not isinstance(domain["origin"],list) or len(domain["origin"])!=3 or not all(map(finite,domain["origin"]))
                    or not positive(domain["size"]) or not positive(row.get("targetEdgeLength"))
                    or components is not None and (type(components) is not int or components<=0)
                    or genus is not None and (type(genus) is not int or genus<0)):
                raise OwnedFault("invalid_resource_profile","Use a calibrated three-axis domain and bounded target metric edge length")
            if row.get("mode")=="open-depth-patch":
                if (type(row.get("boundaryLoops")) is not int or row["boundaryLoops"]<1 or type(components) is not int
                        or type(row.get("topologySource")) is not int or row["topologySource"] not in row.get("depthSources",[])
                        or not positive(row.get("maximumPatchEdgeMetres")) or not positive(row.get("maximumHeldoutRayErrorSigma"))):
                    raise OwnedFault("invalid_resource_profile","Open depth presets require an enrolled fitting topology and independent depth tolerance")
            elif row.get("mode") is not None or not positive(row.get("targetCellSize")) or row["targetCellSize"]>=domain["size"]:
                raise OwnedFault("invalid_resource_profile","Closed depth presets require a resolved smaller metric cell size")
        if scope.get("measuredBearing") is not None:
            _validate_measured_bearing(scope["measuredBearing"],rows,p,set(authorized))
        registrations=scope.get("frameRegistrations")
        if registrations is not None:
            from .geometry_depth_frame_native import validate_feature_frame_registration, validate_frame_registration
            if not isinstance(registrations,dict) or not registrations or len(registrations)>p["maximumSources"]:
                raise OwnedFault("unscoped_local_depth_frame_registration","Choose bounded enrollment of exact original capture digests")
            compatible={row["component"] for row in rows}
            for digest,registration in registrations.items():
                if isinstance(registration,dict) and registration.get("schema")=="asterion.depth-rigid-original-feature-registration/1":
                    validate_feature_frame_registration(registration,digest,scope["frame"],authorized,label,scene_scope=True)
                    if (registration["matchingPolicy"]["maximumDepthPixels"]>p["maximumDepthPixels"]
                            or any(row["sha256"] in registrations for row in registration["worldDepthOriginals"].values())):
                        raise OwnedFault("unscoped_local_depth_frame_registration",
                            "Automatic scene calibration needs distinct original-only references under the native depth extent")
                else:
                    validate_frame_registration(registration,digest,scope["frame"],authorized,label)
                if (not label(registration.get("registeredSubject")) or not label(registration.get("component"))
                        or registration["component"] not in compatible):
                    raise OwnedFault("unscoped_local_depth_frame_registration","Choose the actual subject and signed reconstruction component")
    return deepcopy(value)
